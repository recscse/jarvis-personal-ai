package com.jarvis.app.voice.neural

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.jarvis.core.voice.NeuralVoiceCatalog
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * On-device neural speech (Kokoro-82M through sherpa-onnx). Hindi and English, no network.
 *
 * Each sentence is synthesised on one worker thread and the samples are written to a streaming [AudioTrack] while the
 * synthesis is still running, so speech starts after the first chunk and consecutive sentences play without a gap. A
 * second thread waits for the speaker to finish each sentence so the caller can report "done" at the right time.
 *
 * [cancel] is cheap and safe from any thread: it invalidates everything queued or playing (by bumping a token) and
 * silences the speaker at once. Only sentence lengths and status are logged, never the text.
 */
class KokoroSpeaker(private val models: KokoroModels) {
    private val synthThread = Executors.newSingleThreadExecutor { Thread(it, "jarvis-voice-synth") }
    private val drainThread = Executors.newSingleThreadExecutor { Thread(it, "jarvis-voice-drain") }
    private val token = AtomicInteger(0)
    private val lock = Any()

    @Volatile private var engine: OfflineTts? = null
    @Volatile private var loadFailed = false
    @Volatile private var loading = false
    private var track: AudioTrack? = null
    private var trackToken = -1
    private var framesWritten = 0L

    /** True when this build carries the voice and loading has not failed. */
    fun isAvailable(): Boolean = !loadFailed && models.bundled()

    /** True once the model is loaded, so the next sentence starts without a load delay. */
    fun isReady(): Boolean = engine != null

    /** Unpacks and loads the model in the background (first use takes a few seconds). [onResult] gets true when ready. */
    fun warmUp(onResult: (Boolean) -> Unit) {
        synchronized(lock) {
            if (engine != null) {
                onResult(true)
                return
            }
            if (loadFailed || loading) return
            loading = true
        }
        synthThread.execute {
            val ok = ensureLoaded()
            loading = false
            onResult(ok)
        }
    }

    /**
     * Queues one sentence. [onStart] runs when the first audio is written, [onDone] when it has finished playing, and
     * [onError] if it could not be spoken. Nothing is called for a sentence that [cancel] has invalidated.
     */
    fun speak(
        text: String,
        voice: NeuralVoiceCatalog.Voice,
        speed: Float,
        onStart: () -> Unit,
        onDone: () -> Unit,
        onError: () -> Unit
    ) {
        val myToken = token.get()
        synthThread.execute {
            if (myToken != token.get()) return@execute
            if (!ensureLoaded()) {
                onError()
                return@execute
            }
            val tts = engine ?: run {
                onError()
                return@execute
            }
            val config = GenerationConfig(
                silenceScale = 0.2f,
                speed = speed,
                sid = voice.sid,
                extra = mapOf("lang" to voice.espeakLang)
            )
            var started = false
            try {
                tts.generateWithConfigAndCallback(text, config) { samples ->
                    if (myToken != token.get()) {
                        0
                    } else {
                        if (!started) {
                            started = true
                            onStart()
                        }
                        writeSamples(myToken, tts.sampleRate(), samples)
                        1
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "speech synthesis failed type=${t.javaClass.simpleName}")
                if (myToken == token.get()) onError()
                return@execute
            }
            if (myToken != token.get()) return@execute
            val sampleRate = tts.sampleRate()
            val frames = synchronized(lock) { if (trackToken == myToken) framesWritten else 0L }
            drainThread.execute {
                awaitPlayed(myToken, frames, sampleRate)
                if (myToken == token.get()) onDone()
            }
        }
    }

    /** Stops speaking now and discards everything queued. */
    fun cancel() {
        token.incrementAndGet()
        synchronized(lock) {
            track?.let { runCatching { it.pause(); it.flush(); it.release() } }
            track = null
            trackToken = -1
            framesWritten = 0L
        }
    }

    fun release() {
        cancel()
        synthThread.execute {
            runCatching { engine?.release() }
            engine = null
        }
        synthThread.shutdown()
        drainThread.shutdown()
    }

    /** Runs on the synth thread only. */
    private fun ensureLoaded(): Boolean {
        if (engine != null) return true
        if (loadFailed) return false
        val dir = models.prepare()
        if (dir == null) {
            loadFailed = true
            return false
        }
        return try {
            val started = System.nanoTime()
            val kokoro = OfflineTtsKokoroModelConfig(
                model = File(dir, KokoroModels.MODEL_FILE).absolutePath,
                voices = File(dir, KokoroModels.VOICES_FILE).absolutePath,
                tokens = File(dir, KokoroModels.TOKENS_FILE).absolutePath,
                dataDir = File(dir, KokoroModels.ESPEAK_DIR).absolutePath,
                lang = "en-us"
            )
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(kokoro = kokoro, numThreads = 4, debug = false, provider = "cpu"),
                maxNumSentences = 1
            )
            engine = OfflineTts(assetManager = null, config = config)
            Log.i(TAG, "neural voice loaded ms=${(System.nanoTime() - started) / 1_000_000}")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "neural voice could not load type=${t.javaClass.simpleName}")
            loadFailed = true
            false
        }
    }

    private fun writeSamples(myToken: Int, sampleRate: Int, samples: FloatArray) {
        val target = synchronized(lock) {
            if (myToken != token.get()) {
                null
            } else {
                if (track == null || trackToken != myToken) {
                    track?.let { runCatching { it.release() } }
                    track = buildTrack(sampleRate).also { it.play() }
                    trackToken = myToken
                    framesWritten = 0L
                }
                track
            }
        } ?: return
        var offset = 0
        while (offset < samples.size && myToken == token.get()) {
            val written = runCatching { target.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING) }
                .getOrDefault(-1)
            if (written <= 0) break
            offset += written
        }
        synchronized(lock) { if (trackToken == myToken) framesWritten += offset }
    }

    private fun awaitPlayed(myToken: Int, frames: Long, sampleRate: Int) {
        val target = synchronized(lock) { if (trackToken == myToken) track else null } ?: return
        val deadline = System.nanoTime() + (frames * 1_000_000_000L / sampleRate) + 3_000_000_000L
        while (myToken == token.get() && System.nanoTime() < deadline) {
            val head = runCatching { target.playbackHeadPosition.toLong() }.getOrDefault(Long.MAX_VALUE)
            if (head >= frames) break
            Thread.sleep(15)
        }
    }

    private fun buildTrack(sampleRate: Int): AudioTrack {
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val bufferBytes = maxOf(minBuffer, sampleRate * 2) // about half a second of 32-bit samples
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private companion object {
        const val TAG = "JarvisVoice"
    }
}
