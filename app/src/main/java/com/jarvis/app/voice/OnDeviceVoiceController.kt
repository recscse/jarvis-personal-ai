package com.jarvis.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale

/** Lifecycle-bound, on-device-only speech adapter; never falls back to network speech. */
class OnDeviceVoiceController(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onTranscript: (String) -> Unit,
    private val onError: (String) -> Unit,
    private val settings: VoiceSettings = VoiceSettings(),
    /** Called on a background thread when an utterance finishes playing (not when stopped). */
    private val onSpeechFinished: () -> Unit = {},
    /** Called when the recogniser heard no usable speech; defaults to [onError]. */
    private val onNoSpeech: (String) -> Unit = onError
) {
    private val appContext = context.applicationContext
    private var speechRecognizer: SpeechRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private var selectedOfflineVoice: Voice? = null
    private var destroyed = false

    init {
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

    fun isListening(): Boolean = speechRecognizer != null

    /** True when an offline voice is configured, so [speak] will play and later report completion. */
    fun canSpeak(): Boolean = !destroyed && ttsReady && selectedOfflineVoice != null

    fun startListening() {
        if (destroyed) return
        stopSpeaking()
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
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = onStatus("Processing speech on this device…")
            override fun onError(error: Int) {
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
                val transcript = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                releaseRecognizer()
                if (transcript.isNullOrBlank()) onNoSpeech("I could not recognize that. Please try again.")
                else onTranscript(transcript)
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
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
        val recognizer = speechRecognizer ?: return
        try {
            recognizer.stopListening()
        } catch (_: RuntimeException) {
            releaseRecognizer()
        }
    }

    fun cancelListening() {
        releaseRecognizer()
    }

    fun speak(text: String) {
        if (destroyed || text.isBlank()) return
        stopListening()
        val engine = textToSpeech
        if (!ttsReady || engine == null || selectedOfflineVoice == null) {
            onStatus("No installed offline text-to-speech voice is available. The result remains visible on screen.")
            return
        }
        engine.stop()
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "jarvis-${System.nanoTime()}")
        if (result == TextToSpeech.ERROR) onError("Offline speech output failed. The result remains visible on screen.")
    }

    fun stopSpeaking() {
        textToSpeech?.stop()
    }

    fun shutdown() {
        if (destroyed) return
        destroyed = true
        releaseRecognizer()
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        ttsReady = false
    }

    private fun configureOfflineVoice() {
        val engine = textToSpeech ?: return
        val deviceLocale = Locale.getDefault()
        val voices = engine.voices.orEmpty()
        // Voice names and qualities only; no user content. Helps choose a preferredVoiceName.
        voices.filterNot { it.isNetworkConnectionRequired }
            .sortedBy { it.name }
            .forEach { Log.i(VOICE_TAG, "voice name=${it.name} locale=${it.locale.toLanguageTag()} quality=${it.quality} latency=${it.latency} installed=${TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()}") }
        val selected = settings.selectVoice(voices, deviceLocale)
        if (selected == null) {
            ttsReady = false
            onStatus("No installed offline text-to-speech voice is available. Install a voice pack to enable spoken replies.")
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
            override fun onStart(utteranceId: String?) = onStatus("Speaking…")
            override fun onDone(utteranceId: String?) {
                onStatus("Ready")
                if (!destroyed) onSpeechFinished()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = this@OnDeviceVoiceController.onError("Offline speech output failed.")
            override fun onError(utteranceId: String?, errorCode: Int) = this@OnDeviceVoiceController.onError("Offline speech output failed ($errorCode).")
        })
        onStatus("Offline voice ready (${selected.locale.toLanguageTag()}).")
    }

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

    private companion object { const val VOICE_TAG = "JarvisVoice" }
}
