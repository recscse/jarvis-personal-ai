package com.jarvis.app.asr

import android.content.Context
import java.io.File

/** Speech models that ship inside the APK (assets/asr) and are copied once to app storage, where the engine reads them. */
class TinyAsrModels(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "asr")

    /** Language codes JARVIS can listen in, with the pack file bundled for each. */
    enum class Language(val code: String, val label: String, val asset: String) {
        ENGLISH("en", "English", "en.tzf"),
        HINDI("hi", "हिन्दी", "hi.tzf")
    }

    /** True when the build bundled the models and the native engine could load. */
    fun bundled(): Boolean = TinyAsrNative.loaded && assetExists("silero_vad.onnx") && Language.entries.any { assetExists(it.asset) }

    fun available(): List<Language> = if (!TinyAsrNative.loaded || !assetExists("silero_vad.onnx")) emptyList()
    else Language.entries.filter { assetExists(it.asset) }

    /** Copies the file out of the APK if it is missing or a different size. Call off the main thread. */
    fun pathFor(name: String): String {
        dir.mkdirs()
        val target = File(dir, name)
        val expected = appContext.assets.openFd("asr/$name").use { it.length }
        if (!target.exists() || target.length() != expected) {
            val temp = File(dir, "$name.tmp")
            appContext.assets.open("asr/$name").use { input -> temp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            check(temp.renameTo(target)) { "could not store $name" }
        }
        return target.absolutePath
    }

    private fun assetExists(name: String): Boolean = try {
        appContext.assets.openFd("asr/$name").use { true }
    } catch (_: Exception) {
        false
    }
}
