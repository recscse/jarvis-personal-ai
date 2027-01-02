package com.jarvis.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.jarvis.app.asr.TinyAsrModels
import com.jarvis.app.asr.TinyAsrRecognizer
import com.jarvis.app.voice.neural.KokoroModels
import com.jarvis.app.voice.neural.KokoroSpeaker
import com.jarvis.core.voice.NeuralVoiceCatalog
import com.jarvis.core.voice.SpokenSentenceStream
import com.jarvis.core.voice.SpokenText
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** An installed offline voice the owner can pick in Settings. */
data class VoiceChoice(val name: String, val localeTag: String, val qualityLabel: String, val quality: Int)

/**
 * Lifecycle-bound, on-device-only speech adapter; never falls back to network speech.
 *
 * Speech output is a queue: [beginSpeech], any number of [speakChunk] calls (one per sentence, so speech starts
 * before the whole reply exists), then [endSpeech]. [onSpeechFinished] fires once, when the stream is closed and every
 * queued sentence has played. [speak] is the one-shot form of the same thing.
 */
class OnDeviceVoiceController(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String) -> Unit,
    private val onError: (String) -> Unit,
    private var settings: VoiceSettings = VoiceSettings(),
    /** Called on a background thread when the speech queue has fully played (not when stopped). */
    private val onSpeechFinished: () -> Unit = {},
    /** Called when the recogniser heard no usable speech; defaults to [onError]. */
    private val onNoSpeech: (String) -> Unit = onError,
    /** Microphone level 0..1 while listening, for the on-screen orb. Called on the main thread. */
    private val onLevel: (Float) -> Unit = {},
    /** Words recognised so far while the person is still speaking. Called on the main thread. */
    private val onPartialTranscript: (String) -> Unit = {},
    /** Bundled offline speech models; null or unavailable means Android's on-device recogniser is used instead. */
    private val asrModels: TinyAsrModels? = null,
    /** Language of the bundled recogniser for the next turn. */
    private val asrLanguage: () -> TinyAsrModels.Language = { TinyAsrModels.Language.ENGLISH },
    /** Bundled neural voice (Kokoro); null or not bundled means Android's speech engine speaks instead. */
    neuralModels: KokoroModels? = null
) {
    private val appContext = context.applicationContext
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private var selectedOfflineVoice: Voice? = null
    private var destroyed = false
    private var tinyAsrListening = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val neural: KokoroSpeaker? = neuralModels?.takeIf { it.bundled() }?.let { KokoroSpeaker(it) }
    private val tinyAsr: TinyAsrRecognizer? = asrModels?.takeIf { it.available().isNotEmpty() }?.let { models ->
        TinyAsrRecognizer(
            models = models,
            onReady = { onStatus("Listening on this device…") },
            onLevel = { onLevel(it) },
            onPartial = { onPartialTranscript(it) },
            onFinal = { text ->
                tinyAsrListening = false
                onStatus("Processing speech on this device…")
                onTranscript(text)
            },
            onNoSpeech = {
                tinyAsrListening = false
                onNoSpeech("I did not hear a clear phrase. Please try again.")
            },
            onError = { message ->
                tinyAsrListening = false
                this.onError(message)
            }
        )
    }

    /** True when the bundled TinyASR engine (not Android's recogniser) handles listening. */
    fun usesBundledRecognizer(): Boolean = tinyAsr != null

    // Speech queue state. Utterance ids carry the generation so late callbacks from a stopped queue are ignored.
    private val pending = AtomicInteger(0)
    private val utteranceCounter = AtomicInteger(0)
    @Volatile private var generation = 0
    @Volatile private var streamOpen = false

    init {
        neural?.warmUp { ok ->
            mainHandler.post {
                if (destroyed) return@post
                onStatus(if (ok) "Offline voice ready (neural)." else "The neural voice could not start, so the system voice is used.")
            }
        }
        textToSpeech = TextToSpeech(appContext) { status ->
            if (destroyed) return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) {
                ttsReady = false
                onStatus("Offline speech output could not be initialized.")
            } else {
                configureOfflineVoice()
            }
        }
    }

    fun isListening(): Boolean = speechRecognizer != null || tinyAsrListening

    /** True when an offline voice is configured, so speech will play and later report completion. */
    fun canSpeak(): Boolean = !destroyed && (neuralVoiceNow() != null || (ttsReady && selectedOfflineVoice != null))

    /** The neural voice the owner chose (or the default under "Automatic"); null when a system voice is chosen or none is bundled. */
    private fun neuralChoice(): NeuralVoiceCatalog.Voice? {
        if (neural == null || !neural.isAvailable()) return null
        val name = settings.preferredVoiceName ?: return NeuralVoiceCatalog.default
        return NeuralVoiceCatalog.byPrefName(name)
    }

    /** The neural voice to use right now: chosen, and already loaded. Until it is loaded the system voice fills in. */
    private fun neuralVoiceNow(): NeuralVoiceCatalog.Voice? = neuralChoice()?.takeIf { neural?.isReady() == true }

    /** Installed offline voices for the language families JARVIS supports, best first. */
    fun voiceChoices(): List<VoiceChoice> {
        val neuralChoices = if (neural?.isAvailable() == true) {
            NeuralVoiceCatalog.ENGLISH.map { VoiceChoice(it.prefName, it.localeTag, "Neural: ${it.label}", NEURAL_QUALITY) }
        } else {
            emptyList()
        }
        val engine = textToSpeech
        val system = if (engine == null || !ttsReady) {
            emptyList()
        } else {
            settings.usableVoices(engine.voices.orEmpty(), Locale.getDefault())
                .sortedWith(compareBy<Voice>({ -it.quality }, { it.latency }, { it.name }))
                .map { VoiceChoice(it.name, it.locale.toLanguageTag(), qualityLabel(it.quality), it.quality) }
        }
        return neuralChoices + system
    }

    fun currentVoiceName(): String? = neuralChoice()?.prefName ?: selectedOfflineVoice?.name

    /** Applies new voice settings (voice, rate, pitch) and re-selects the voice. */
    fun updateSettings(newSettings: VoiceSettings) {
        settings = newSettings
        if (!destroyed && textToSpeech != null) configureOfflineVoice(announce = false)
    }

    fun startListening() {
        if (destroyed) return
        stopSpeaking()
        val bundled = tinyAsr
        if (bundled != null && asrModels != null && asrModels.available().contains(asrLanguage())) {
            onStatus("Starting speech engine…")
            tinyAsrListening = bundled.start(asrLanguage())
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        ) {
            onError("On-device speech recognition is unavailable. Install an offline speech recognition pack and try again.")
            return
        }
        releaseRecognizer()
        val recognizer = try {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } catch (error: RuntimeException) {
            onError(error.message ?: "Could not start the on-device speech recognizer.")
            return
        }
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = onStatus("Listening on this device…")
            override fun onBeginningOfSpeech() = onStatus("Listening…")
            override fun onRmsChanged(rmsdB: Float) = onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                onLevel(0f)
                onStatus("Processing speech on this device…")
            }
            override fun onError(error: Int) {
                onLevel(0f)
                releaseRecognizer()
                val message = recognitionErrorMessage(error)
                Log.i(VOICE_TAG, "recognition error code=$error")
                // No speech, or the service still releasing the previous session: both are transient in conversation.
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                ) onNoSpeech(message)
                else this@OnDeviceVoiceController.onError(message)
            }
            override fun onResults(results: Bundle?) {
                onLevel(0f)
                val transcript = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                releaseRecognizer()
                if (transcript.isNullOrBlank()) onNoSpeech("I could not recognize that. Please try again.")
                else onTranscript(transcript)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!partial.isNullOrBlank()) onPartialTranscript(partial)
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        try {
            recognizer.startListening(intent)
        } catch (error: RuntimeException) {
            releaseRecognizer()
            onError(error.message ?: "Could not begin listening.")
        }
    }

    fun stopListening() {
        if (tinyAsrListening) { tinyAsr?.stop(); return }
        val recognizer = speechRecognizer ?: return
        try {
            recognizer.stopListening()
        } catch (_: RuntimeException) {
            releaseRecognizer()
        }
    }

    fun cancelListening() {
        onLevel(0f)
        if (tinyAsrListening) { tinyAsrListening = false; tinyAsr?.cancel() }
        releaseRecognizer()
    }

    /** Starts a new spoken reply, discarding anything still queued from an earlier one. */
    fun beginSpeech() {
        if (destroyed) return
        stopListening()
        generation++
        pending.set(0)
        streamOpen = true
        neural?.cancel()
        textToSpeech?.stop()
    }

    /** Queues one sentence (or short passage). Safe to call while earlier sentences are still playing. */
    fun speakChunk(text: String) {
        if (destroyed) return
        val spoken = SpokenText.clean(text)
        if (spoken.isEmpty()) return
        neuralVoiceNow()?.let { chosen ->
            speakNeural(spoken, chosen)
            return
        }
        val engine = textToSpeech
        if (!ttsReady || engine == null || selectedOfflineVoice == null) {
            onStatus("No installed offline text-to-speech voice is available. The result remains visible on screen.")
            return
        }
        pending.incrementAndGet()
        val id = "jarvis-$generation:${utteranceCounter.incrementAndGet()}"
        val result = engine.speak(spoken, TextToSpeech.QUEUE_ADD, Bundle(), id)
        if (result == TextToSpeech.ERROR) {
            pending.decrementAndGet()
            onError("Offline speech output failed. The result remains visible on screen.")
        }
    }

    private fun speakNeural(spoken: String, chosen: NeuralVoiceCatalog.Voice) {
        val engine = neural ?: return
        val speaking = generation
        pending.incrementAndGet()
        engine.speak(
            text = spoken,
            voice = NeuralVoiceCatalog.voiceFor(spoken, chosen),
            speed = settings.speechRate,
            onStart = { if (speaking == generation && !destroyed) onStatus("Speaking…") },
            onDone = {
                if (speaking == generation && !destroyed && pending.decrementAndGet() <= 0) {
                    pending.set(0)
                    if (!streamOpen) {
                        onStatus("Ready")
                        onSpeechFinished()
                    }
                }
            },
            onError = {
                if (speaking == generation && !destroyed) {
                    pending.decrementAndGet()
                    this@OnDeviceVoiceController.onError("Offline speech output failed. The result remains visible on screen.")
                }
            }
        )
    }

    /** Closes the reply. [onSpeechFinished] fires once everything queued has played (immediately if nothing is queued). */
    fun endSpeech() {
        if (destroyed) return
        streamOpen = false
        if (pending.get() <= 0) {
            pending.set(0)
            onStatus("Ready")
            onSpeechFinished()
        }
    }

    /** One-shot speech: the whole text, split into sentences so playback starts at the first one. */
    fun speak(text: String) {
        if (destroyed || text.isBlank()) return
        beginSpeech()
        SpokenSentenceStream().finish(text).forEach { speakChunk(it) }
        endSpeech()
    }

    fun stopSpeaking() {
        // A new generation makes callbacks from the interrupted queue harmless.
        generation++
        pending.set(0)
        streamOpen = false
        neural?.cancel()
        textToSpeech?.stop()
    }

    fun shutdown() {
        if (destroyed) return
        destroyed = true
        tinyAsr?.release()
        neural?.release()
        releaseRecognizer()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsReady = false
    }

    private fun configureOfflineVoice(announce: Boolean = true) {
        val engine = textToSpeech ?: return
        val deviceLocale = Locale.getDefault()
        val voices = engine.voices.orEmpty()
        // Voice names and qualities only; no user content. Helps choose a preferredVoiceName.
        if (announce) voices.filterNot { it.isNetworkConnectionRequired }
            .sortedBy { it.name }
            .forEach { Log.i(VOICE_TAG, "voice name=${it.name} locale=${it.locale.toLanguageTag()} quality=${it.quality} latency=${it.latency} installed=${TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()}") }
        val selected = settings.selectVoice(voices, deviceLocale)
        if (selected == null) {
            ttsReady = false
            // With the bundled neural voice there is nothing for the owner to install, so say nothing.
            if (neural?.isAvailable() != true) {
                onStatus("No installed offline text-to-speech voice is available. Install a voice pack to enable spoken replies.")
            }
            return
        }
        val languageStatus = engine.setLanguage(selected.locale)
        val voiceStatus = engine.setVoice(selected)
        if (languageStatus == TextToSpeech.LANG_MISSING_DATA ||
            languageStatus == TextToSpeech.LANG_NOT_SUPPORTED || voiceStatus == TextToSpeech.ERROR
        ) {
            ttsReady = false
            onStatus("The installed offline voice is not supported by the speech engine.")
            return
        }
        engine.setSpeechRate(settings.speechRate)
        engine.setPitch(settings.pitch)
        selectedOfflineVoice = selected
        ttsReady = true
        Log.i(VOICE_TAG, "selected voice=${selected.name} locale=${selected.locale.toLanguageTag()} quality=${selected.quality}")
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (isCurrent(utteranceId)) onStatus("Speaking…")
            }
            override fun onDone(utteranceId: String?) {
                if (!isCurrent(utteranceId) || destroyed) return
                if (pending.decrementAndGet() <= 0) {
                    pending.set(0)
                    if (!streamOpen) {
                        onStatus("Ready")
                        onSpeechFinished()
                    }
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = handleUtteranceError(utteranceId, null)
            override fun onError(utteranceId: String?, errorCode: Int) = handleUtteranceError(utteranceId, errorCode)
        })
        if (announce) onStatus("Offline voice ready (${selected.locale.toLanguageTag()}).")
    }

    private fun handleUtteranceError(utteranceId: String?, errorCode: Int?) {
        if (!isCurrent(utteranceId)) return
        pending.decrementAndGet()
        this@OnDeviceVoiceController.onError("Offline speech output failed${errorCode?.let { " ($it)" } ?: ""}.")
    }

    private fun isCurrent(utteranceId: String?): Boolean = utteranceId?.startsWith("jarvis-$generation:") == true

    private fun releaseRecognizer() {
        val recognizer = speechRecognizer ?: return
        speechRecognizer = null
        try {
            recognizer.cancel()
        } catch (_: RuntimeException) {
            // The service may already have closed its session.
        }
        recognizer.destroy()
    }

    private fun qualityLabel(quality: Int): String = when {
        quality >= Voice.QUALITY_VERY_HIGH -> "Studio"
        quality >= Voice.QUALITY_HIGH -> "High"
        quality >= Voice.QUALITY_NORMAL -> "Standard"
        else -> "Basic"
    }

    private fun recognitionErrorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Microphone audio could not be captured."
        SpeechRecognizer.ERROR_CLIENT -> "Speech recognition was interrupted. Please try again."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "The on-device recognizer reported a service/network error. No cloud fallback was attempted."
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "I did not hear a clear phrase. Please try again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech recognizer is busy. Please try again."
        else -> "Speech recognition failed (code $error)."
    }

    private companion object {
        const val VOICE_TAG = "JarvisVoice"
        const val NEURAL_QUALITY = 1000
    }
}
