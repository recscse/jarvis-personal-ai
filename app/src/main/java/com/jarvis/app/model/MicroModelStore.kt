package com.jarvis.app.model

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.jarvis.core.micro.JmmException
import com.jarvis.core.micro.JmmReader
import com.jarvis.core.micro.MicroGeneration
import com.jarvis.core.micro.MicroGptRuntime
import com.jarvis.core.micro.MicroModelSettings
import com.jarvis.core.micro.MicroSpecialist
import com.jarvis.core.tools.ToolRegistry
import java.io.File
import java.security.MessageDigest

/**
 * Imports owner-trained `.jmm` micro-models (docs/SPECIALIST_MODELS_SPEC.md §6.3) into private app storage.
 *
 * Files are chosen by the owner through the document picker; nothing is downloaded. A file is accepted only if it parses,
 * names a known specialist and carries the app's current `tools_hash`. After import the model is loaded once and a fixed
 * probe text is generated to measure load and generation time; only numbers are logged. Imported models are not used to
 * route commands unless adopted and switched on (spec phase P6, [MicroModelSettings.adoptionProblem]).
 */
class MicroModelStore(
    context: Context,
    private val toolsHash: String,
    private val settings: MicroModelSettings = MicroModelSettings(),
) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("jarvis_micro_models", Context.MODE_PRIVATE)
    private val directory = File(appContext.filesDir, "micro")

    /** [adoptionProblem] is null when the model may route commands; [enabled] is the owner's switch. */
    data class Installed(
        val name: String,
        val version: String,
        val sha256: String,
        val bytes: Long,
        val quantized: Boolean,
        val adoptionProblem: String?,
        val enabled: Boolean,
    )

    data class ImportReport(val installed: Installed, val loadMillis: Long, val generateMillis: Long, val generation: MicroGeneration)

    /** Installed models whose file still exists, in [MicroModelSettings.knownModels] order. */
    fun installed(): List<Installed> = settings.knownModels.mapNotNull { name ->
        val file = File(directory, "$name.jmm")
        val version = preferences.getString("$name.version", null)
        val sha = preferences.getString("$name.sha256", null)
        if (!file.isFile || version == null || sha == null) null
        else Installed(
            name, version, sha, file.length(), preferences.getBoolean("$name.quantized", false),
            adoptionProblem(preferences.getString("$name.adoption_problem", null)),
            preferences.getBoolean("$name.enabled", false),
        )
    }

    /** Stored as "" when the model passed, the reason when it did not; absent for files imported before P6. */
    private fun adoptionProblem(stored: String?): String? = when {
        stored == null -> NOT_CHECKED
        stored.isEmpty() -> null
        else -> stored
    }

    /** The owner's switch. A model can be switched on only when its adoption record passes the app's re-check. */
    fun setEnabled(name: String, enabled: Boolean) {
        val model = installed().firstOrNull { it.name == name } ?: throw IllegalArgumentException("No $name micro-model is imported.")
        require(!enabled || model.adoptionProblem == null) { "$name cannot route commands: ${model.adoptionProblem}" }
        preferences.edit().putBoolean("$name.enabled", enabled).apply()
    }

    /**
     * Loads every switched-on model whose file is unchanged since import and still passes the adoption re-check.
     * Anything else is switched off. Each specialist is constrained to [callable] tools of its domain. Call off the main
     * thread.
     */
    fun loadSpecialists(callable: ToolRegistry): List<MicroSpecialist> = installed().filter { it.enabled }.mapNotNull { model ->
        val bytes = File(directory, "${model.name}.jmm").readBytes()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val file = runCatching { JmmReader.read(bytes, toolsHash, settings.maxFileBytes) }.getOrNull()
        val problem = when {
            sha != model.sha256 -> "the file changed after import"
            file == null -> "the file no longer matches this app's tool list"
            else -> settings.adoptionProblem(file)
        }
        val domain = MicroSpecialist.DOMAINS[model.name]
        if (problem != null || file == null || domain == null) {
            preferences.edit().putBoolean("${model.name}.enabled", false).putString("${model.name}.adoption_problem", problem ?: "unknown specialist").apply()
            null
        } else {
            MicroSpecialist.of(file, domain, settings, callable)
        }
    }

    /** Copies, validates, installs and benchmarks the selected file. Throws [IllegalArgumentException] with a user-facing reason. */
    fun import(uri: Uri): ImportReport {
        require(directory.exists() || directory.mkdirs()) { "Could not create private micro-model storage." }
        val bytes = readLimited(uri)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val model = try {
            JmmReader.read(bytes, expectedToolsHash = toolsHash, maxFileBytes = settings.maxFileBytes)
        } catch (error: JmmException) {
            throw IllegalArgumentException(userMessage(error), error)
        }
        require(model.name in settings.knownModels) {
            "Unknown micro-model \"${model.name}\". Expected one of: ${settings.knownModels.joinToString()}."
        }

        val destination = File(directory, "${model.name}.jmm")
        val temporary = File(directory, "${model.name}-${System.nanoTime()}.partial")
        try {
            temporary.writeBytes(bytes)
            if (destination.exists()) require(destination.delete()) { "Could not replace the previous ${model.name} model." }
            require(temporary.renameTo(destination)) { "Could not finalize the imported micro-model." }
        } finally {
            temporary.delete()
        }
        preferences.edit()
            .putString("${model.name}.version", model.version)
            .putString("${model.name}.sha256", sha256)
            .putBoolean("${model.name}.quantized", model.quantized)
            .putString("${model.name}.adoption_problem", settings.adoptionProblem(model) ?: "")
            // A newly imported file always starts switched off; the owner switches it on deliberately.
            .putBoolean("${model.name}.enabled", false)
            .apply()
        val installed = Installed(model.name, model.version, sha256, bytes.size.toLong(), model.quantized, settings.adoptionProblem(model), false)
        return benchmark(installed, destination)
    }

    /** Loads the installed file from disk and times one generation of the fixed probe text (spec §6.4 targets). */
    private fun benchmark(installed: Installed, file: File): ImportReport {
        val loadStart = SystemClock.elapsedRealtime()
        val runtime = MicroGptRuntime(JmmReader.read(file.readBytes(), toolsHash, settings.maxFileBytes))
        val loadMillis = SystemClock.elapsedRealtime() - loadStart
        val generateStart = SystemClock.elapsedRealtime()
        val generation = runtime.generate(settings.probeText, settings)
        val generateMillis = SystemClock.elapsedRealtime() - generateStart
        // Numbers and fixed identifiers only: never the generated text.
        Log.i(PERF_TAG, "event=micro_load model=${installed.name} bytes=${installed.bytes} int8=${installed.quantized} load_ms=$loadMillis")
        Log.i(
            PERF_TAG,
            "event=micro_generate model=${installed.name} chars=${generation.text.length} tokens=${generation.tokens} " +
                "status=${generation.status} gen_ms=$generateMillis",
        )
        return ImportReport(installed, loadMillis, generateMillis, generation)
    }

    private fun readLimited(uri: Uri): ByteArray {
        val input = appContext.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open the selected micro-model file.")
        return input.use { source ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                require(out.size() + read <= settings.maxFileBytes) { "Micro-model file exceeds the ${settings.maxFileBytes / (1024 * 1024)} MiB limit." }
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
    }

    private fun userMessage(error: JmmException): String = when (error.code) {
        JmmException.Code.TOOLS_HASH_MISMATCH ->
            "This micro-model was trained for a different tool list (tools_hash mismatch). Retrain it from the current tool schema export."
        JmmException.Code.BAD_MAGIC -> "This is not a JARVIS micro-model (.jmm) file."
        JmmException.Code.TOO_LARGE -> "Micro-model file is too large."
        else -> "Not a valid JARVIS micro-model (${error.code.name.lowercase()}): ${error.message}"
    }

    companion object {
        private const val PERF_TAG = LiteRtLocalConversationRuntime.PERF_TAG
        private const val NOT_CHECKED = "imported before adoption checks existed; import it again"
    }
}
