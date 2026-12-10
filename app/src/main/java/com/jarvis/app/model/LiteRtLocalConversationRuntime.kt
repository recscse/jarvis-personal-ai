package com.jarvis.app.model

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.jarvis.core.conversation.ConversationalModelGateway
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.collect

/**
 * Owns LiteRT-LM Engine and Conversation on one dedicated executor, as required by the runtime.
 * Settings (backend, sampling, persona, limits) come from [ModelRuntimeSettings].
 * Performance metrics are logged under [PERF_TAG] as numbers only; prompts and responses are never logged.
 */
class LiteRtLocalConversationRuntime(
    context: Context,
    private val onStatus: (String, Boolean, Boolean) -> Unit,
    private val onComplete: (String) -> Unit,
    private val onError: (String) -> Unit,
    initialSettings: ModelRuntimeSettings = ModelRuntimeSettings()
) : ConversationalModelGateway {
    @Volatile var settings: ModelRuntimeSettings = initialSettings
        private set
    private var loadedBackend: InferenceBackend? = null
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "jarvis-local-llm").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutex = Mutex()
    private val sendInFlight = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var loadedModelPath: String? = null
    @Volatile private var ready = false
    @Volatile private var busy = false
    @Volatile private var cancellationRequested = false

    /** Applies new settings; a backend change reloads the model on the next [load]. */
    fun updateSettings(newSettings: ModelRuntimeSettings) {
        settings = newSettings
    }

    fun load(modelPath: String) {
        if (closed.get()) return
        scope.launch {
            mutex.withLock {
                if (loadedModelPath == modelPath && ready && loadedBackend == settings.backend) return@withLock
                ready = false
                onStatus("Preparing local model…", false, busy)
                closeLoadedResources()
                val loadStartedAt = SystemClock.elapsedRealtime()
                val candidate = try {
                    Engine(
                        EngineConfig(
                            modelPath = modelPath,
                            backend = settings.liteRtBackend(),
                            cacheDir = appContext.cacheDir.absolutePath
                        )
                    )
                } catch (error: Exception) {
                    onStatus("Could not create the local model engine: ${error.message ?: error.javaClass.simpleName}", false, false)
                    return@withLock
                } catch (error: LinkageError) {
                    onStatus("The local model runtime could not load its native libraries: ${error.message ?: error.javaClass.simpleName}", false, false)
                    return@withLock
                }
                try {
                    candidate.initialize()
                } catch (error: Exception) {
                    // LiteRT-LM requires that an Engine whose initialize() failed is not closed.
                    onStatus("Model load failed: ${error.message ?: error.javaClass.simpleName}", false, false)
                    return@withLock
                } catch (error: LinkageError) {
                    onStatus("The local model runtime failed to load native code: ${error.message ?: error.javaClass.simpleName}", false, false)
                    return@withLock
                }
                engine = candidate
                try {
                    conversation = candidate.createConversation(conversationConfig())
                    loadedModelPath = modelPath
                    loadedBackend = settings.backend
                    ready = true
                    val loadMillis = SystemClock.elapsedRealtime() - loadStartedAt
                    Log.i(PERF_TAG, "event=model_load backend=${settings.backend} load_ms=$loadMillis model_bytes=${File(modelPath).length()}")
                    onStatus("Local model ready in ${"%.1f".format(loadMillis / 1000.0)} s. ${settings.backend} inference is active.", true, false)
                } catch (error: Exception) {
                    try { candidate.close() } catch (_: Exception) { }
                    engine = null
                    loadedModelPath = null
                    conversation = null
                    onStatus("Could not create a model conversation: ${error.message ?: error.javaClass.simpleName}", false, false)
                }
            }
        }
    }

    override suspend fun generate(prompt: String, onPartial: (String) -> Unit): String {
        check(!closed.get()) { "Local model runtime is closed" }
        check(sendInFlight.compareAndSet(false, true)) { "A response is already being generated" }
        try {
            return kotlinx.coroutines.withContext(dispatcher) {
                mutex.withLock {
                    val activeConversation = checkNotNull(conversation) { "Load a local .litertlm model first" }
                    check(ready) { "The local model is not ready" }
                    busy = true
                    onStatus("Generating on this device…", true, true)
                    val response = StringBuilder()
                    cancellationRequested = false
                    val startedAt = SystemClock.elapsedRealtime()
                    var firstChunkAt = -1L
                    try {
                        activeConversation.sendMessageAsync(prompt + settings.userTurnSuffix).collect { chunk ->
                            if (firstChunkAt < 0) firstChunkAt = SystemClock.elapsedRealtime()
                            val remaining = settings.maxResponseCharacters - response.length
                            if (remaining > 0) {
                                response.append(chunk.toString().take(remaining))
                                onPartial(response.toString())
                            }
                            if (response.length >= settings.maxResponseCharacters) activeConversation.cancelProcess()
                        }
                        val finalText = response.toString().trim()
                        logGeneration(startedAt, firstChunkAt, prompt.length, finalText.length)
                        if (finalText.isNotBlank() && !cancellationRequested) onComplete(finalText)
                        finalText
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        onError(error.message ?: "Local model generation failed")
                        throw error
                    } finally {
                        busy = false
                        onStatus(if (ready) "Local model ready." else "Local model unavailable.", ready, false)
                    }
                }
            }
        } finally {
            sendInFlight.set(false)
        }
    }

    fun cancelCurrentGeneration() {
        if (closed.get()) return
        if (sendInFlight.get()) cancellationRequested = true
        scope.launch {
            try {
                conversation?.cancelProcess()
            } catch (_: Exception) {
                // No generation is active or the native operation has already completed.
            }
        }
    }

    override suspend fun resetConversation() {
        check(!closed.get()) { "Local model runtime is closed" }
        kotlinx.coroutines.withContext(dispatcher) {
            mutex.withLock {
                check(!busy) { "Wait for the current response to finish before clearing the conversation" }
                val activeEngine = checkNotNull(engine) { "No local model is loaded" }
                val previousConversation = conversation
                conversation = null
                previousConversation?.close()
                conversation = activeEngine.createConversation(conversationConfig())
                onStatus("New conversation started. The model remains loaded.", true, false)
            }
        }
    }

    fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        cancellationRequested = true
        scope.launch {
            // cancelProcess is serialized on the same owner thread, then resources close once the flow exits.
            try {
                conversation?.cancelProcess()
            } catch (_: Exception) {
                // The conversation may already have completed or been released.
            }
            mutex.withLock { closeLoadedResources() }
            dispatcher.close()
        }
    }

    private fun closeLoadedResources() {
        ready = false
        val previousConversation = conversation
        val previousEngine = engine
        conversation = null
        engine = null
        loadedModelPath = null
        loadedBackend = null
        try {
            previousConversation?.close()
        } finally {
            previousEngine?.close()
        }
    }

    private fun conversationConfig() = ConversationConfig(
        systemInstruction = Contents.of(settings.systemInstruction),
        samplerConfig = SamplerConfig(topK = settings.topK, topP = settings.topP, temperature = settings.temperature)
    )

    /** Logs timing and sizes only. Character counts approximate output length; they are not token counts. */
    private fun logGeneration(startedAt: Long, firstChunkAt: Long, promptCharacters: Int, responseCharacters: Int) {
        val finishedAt = SystemClock.elapsedRealtime()
        val totalMillis = finishedAt - startedAt
        val firstTokenMillis = if (firstChunkAt >= 0) firstChunkAt - startedAt else -1
        val streamMillis = if (firstChunkAt >= 0) finishedAt - firstChunkAt else 0
        val charsPerSecond = if (streamMillis > 0) responseCharacters * 1000.0 / streamMillis else 0.0
        Log.i(
            PERF_TAG,
            "event=generate backend=${settings.backend} ttft_ms=$firstTokenMillis total_ms=$totalMillis " +
                "prompt_chars=$promptCharacters response_chars=$responseCharacters chars_per_s=${"%.1f".format(charsPerSecond)} " +
                "cancelled=$cancellationRequested"
        )
    }

    companion object { const val PERF_TAG = "JarvisPerf" }
}

/** Copies a user-selected LiteRT-LM model into private app storage; it never downloads model weights. */
class LocalModelFileStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("jarvis_local_model", Context.MODE_PRIVATE)

    fun savedModel(): File? = preferences.getString(KEY_MODEL_PATH, null)
        ?.let(::File)
        ?.takeIf { it.isFile && it.length() > MIN_MODEL_BYTES }

    fun savedModelDisplayName(): String? = preferences.getString(KEY_MODEL_DISPLAY_NAME, null)

    fun importModel(uri: android.net.Uri): File {
        val name = queryDisplayName(uri)
        require(name.endsWith(".litertlm", ignoreCase = true)) {
            "Choose a LiteRT-LM .litertlm model file. Model files are not downloaded by JARVIS."
        }
        val directory = File(appContext.filesDir, "models")
        require(directory.exists() || directory.mkdirs()) { "Could not create private model storage" }
        val available = android.os.StatFs(directory.absolutePath).availableBytes
        require(available > MIN_FREE_SPACE_BYTES) { "Not enough free storage to import a local model" }

        val temporary = File(directory, "assistant-model-${System.nanoTime()}.partial")
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        try {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Could not open the selected model file")
            input.use { source ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        require(copied <= MAX_MODEL_BYTES) { "Model file exceeds the 3 GiB import limit" }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            require(copied > MIN_MODEL_BYTES) { "The selected file is too small to be a valid language model" }
            val fingerprint = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(16)
            val destination = File(directory, "assistant-$fingerprint.litertlm")
            if (destination.exists()) temporary.delete()
            else require(temporary.renameTo(destination)) { "Could not finalize the imported model file" }
            preferences.edit()
                .putString(KEY_MODEL_PATH, destination.absolutePath)
                .putString(KEY_MODEL_DISPLAY_NAME, name)
                .apply()
            return destination
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }

    private fun queryDisplayName(uri: android.net.Uri): String {
        appContext.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index) ?: ""
                }
            }
        return uri.lastPathSegment.orEmpty()
    }

    companion object {
        private const val KEY_MODEL_PATH = "model_path"
        private const val KEY_MODEL_DISPLAY_NAME = "model_display_name"
        private const val MIN_MODEL_BYTES = 1_000_000L
        private const val MIN_FREE_SPACE_BYTES = 128L * 1024 * 1024
        private const val MAX_MODEL_BYTES = 3L * 1024 * 1024 * 1024
    }
}
