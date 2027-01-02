package com.jarvis.app.asr

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.sqrt

/**
 * Offline speech recognition with TinyASR: records the microphone at 16 kHz, streams it into the engine, reports the
 * live words while the person speaks, and finishes when the engine hears the end of the sentence. Nothing leaves the
 * phone. Callbacks arrive on the main thread.
 */
class TinyAsrRecognizer(
    private val models: TinyAsrModels,
    private val onReady: () -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onFinal: (String) -> Unit,
    private val onNoSpeech: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var thread: Thread? = null
    @Volatile private var stopRequested = false
    @Volatile private var cancelled = false

    // Engines stay loaded between turns (about 120 MiB per pack), so the second question starts instantly.
    private var loadedLanguage: TinyAsrModels.Language? = null
    private var handle: Long = 0

    fun isRunning(): Boolean = thread?.isAlive == true

    /** Begins a turn in [language]. Returns false if a turn is already running. */
    fun start(language: TinyAsrModels.Language, maxSeconds: Int = 25, silenceSeconds: Float = 7f): Boolean {
        if (isRunning()) return false
        stopRequested = false
        cancelled = false
        val worker = Thread({ run(language, maxSeconds, silenceSeconds) }, "jarvis-asr")
        thread = worker
        worker.start()
        return true
    }

    /** Ends the turn now and delivers what was heard. */
    fun stop() { stopRequested = true }

    /** Ends the turn and drops the result. */
    fun cancel() { cancelled = true; stopRequested = true }

    /** Frees the engine's memory. Call when the app no longer needs speech. */
    fun release() {
        cancel()
        val worker = thread
        if (worker != null && worker.isAlive) worker.join(1500)
        synchronized(this) {
            if (handle != 0L) TinyAsrNative.free(handle)
            handle = 0
            loadedLanguage = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun run(language: TinyAsrModels.Language, maxSeconds: Int, silenceSeconds: Float) {
        var record: AudioRecord? = null
        var session = 0L
        try {
            val engine = ensureLoaded(language) ?: return
            session = TinyAsrNative.sessionNew(engine, language.code)
            if (session == 0L) {
                post { onError("Speech engine could not start: ${TinyAsrNative.errorText()}") }
                return
            }
            val chunk = SAMPLE_RATE / 10
            val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT, maxOf(minBytes, chunk * 4 * 4)
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                post { onError("Microphone could not be opened.") }
                return
            }
            record.startRecording()
            post { onReady() }

            val transcript = TinyAsrTranscript()
            val pcm = FloatArray(chunk)
            var heardSamples = 0L
            val limit = maxSeconds.toLong() * SAMPLE_RATE
            var lastSpeechAt = 0L
            while (!stopRequested && heardSamples < limit) {
                val read = record.read(pcm, 0, chunk, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    post { onError("Microphone stopped delivering audio.") }
                    break
                }
                heardSamples += read
                post(levelOf(pcm, read)) { onLevel(it) }
                val changed = transcript.apply(TinyAsrNative.push(session, pcm, read)?.toString(Charsets.UTF_8))
                if (changed) {
                    lastSpeechAt = heardSamples
                    val live = transcript.text()
                    post { onPartial(live) }
                }
                if (transcript.endOfTurn && transcript.hasSpeech()) break
                if (!transcript.hasSpeech() && heardSamples > silenceSeconds * SAMPLE_RATE) break
                // Words heard but the engine never signalled end of turn: stop after a long quiet spell.
                if (transcript.hasSpeech() && heardSamples - lastSpeechAt > 2.5f * SAMPLE_RATE) break
            }
            record.stop()
            transcript.apply(TinyAsrNative.finish(session)?.toString(Charsets.UTF_8))
            val text = transcript.finalText().ifBlank { transcript.text() }
            if (cancelled) return
            post { if (text.isBlank()) onNoSpeech() else onFinal(text) }
        } catch (error: Throwable) {
            Log.w(TAG, "recognition failed: ${error.javaClass.simpleName}")
            post { onError("Speech recognition failed: ${error.message ?: error.javaClass.simpleName}") }
        } finally {
            post { onLevel(0f) }
            record?.let { try { it.release() } catch (_: Exception) { } }
            if (session != 0L) TinyAsrNative.sessionFree(session)
            thread = null
        }
    }

    @Synchronized
    private fun ensureLoaded(language: TinyAsrModels.Language): Long? {
        if (handle != 0L && loadedLanguage == language) return handle
        if (handle != 0L) { TinyAsrNative.free(handle); handle = 0; loadedLanguage = null }
        return try {
            val loaded = TinyAsrNative.load(models.pathFor(language.asset), models.pathFor("silero_vad.onnx"))
            if (loaded == 0L) {
                post { onError("Speech model could not load: ${TinyAsrNative.errorText()}") }
                null
            } else {
                TinyAsrNative.tune(loaded)
                handle = loaded
                loadedLanguage = language
                loaded
            }
        } catch (error: Exception) {
            post { onError("Speech model is missing from this build: ${error.message}") }
            null
        }
    }

    private fun levelOf(pcm: FloatArray, n: Int): Float {
        var sum = 0.0
        for (i in 0 until n) sum += pcm[i] * pcm[i]
        return (sqrt(sum / n).toFloat() * 9f).coerceIn(0f, 1f)
    }

    private fun post(block: () -> Unit) { main.post { if (!cancelled) block() } }
    private fun post(level: Float, block: (Float) -> Unit) { main.post { block(level) } }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val TAG = "TinyAsr"
    }
}
