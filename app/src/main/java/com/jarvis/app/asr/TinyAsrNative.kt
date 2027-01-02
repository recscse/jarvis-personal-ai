package com.jarvis.app.asr

/** JNI surface of the TinyASR engine (see app/src/main/cpp/jarvis_asr.c). Strings cross as UTF-8 bytes. */
internal object TinyAsrNative {
    val loaded: Boolean = try {
        System.loadLibrary("jarvis_asr")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @JvmStatic external fun version(): Int
    @JvmStatic external fun load(asrPath: String, vadPath: String): Long
    @JvmStatic external fun lastError(): ByteArray?
    @JvmStatic external fun tune(models: Long): Int
    @JvmStatic external fun free(models: Long)
    @JvmStatic external fun sessionNew(models: Long, lang: String): Long
    @JvmStatic external fun push(session: Long, pcm: FloatArray, n: Int): ByteArray?
    @JvmStatic external fun finish(session: Long): ByteArray?
    @JvmStatic external fun sessionFree(session: Long)

    fun errorText(): String = lastError()?.toString(Charsets.UTF_8).orEmpty().ifBlank { "unknown error" }
}
