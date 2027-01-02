package com.jarvis.app.voice.neural

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import java.io.File

/**
 * Locates the neural voice model bundled in the APK (`assets/tts/kokoro`, put there by `scripts/fetch-kokoro.sh`) and
 * unpacks it once into app-private storage, because the phonemizer data must be read from real files.
 *
 * The copy is idempotent and crash-safe: files are written under a temporary name and a marker is written last, so an
 * interrupted copy is redone on the next start. Nothing leaves the device.
 */
class KokoroModels(context: Context) {
    private val appContext = context.applicationContext
    private val assets: AssetManager = appContext.assets
    private val target = File(appContext.filesDir, "tts/kokoro")

    /** True when this build contains the voice files; false means JARVIS keeps using Android's speech engine. */
    fun bundled(): Boolean = runCatching { assets.list(ASSET_ROOT)?.contains(MODEL_FILE) == true }.getOrDefault(false)

    /** Unpacks the files if needed and returns the directory, or null when the build has no voice or copying failed. */
    @Synchronized
    fun prepare(): File? {
        if (!bundled()) return null
        // The marker holds the install/update time, so a new build unpacks its own files again and an old one is reused.
        val stamp = runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime.toString() }
            .getOrDefault("0")
        val marker = File(target, READY_MARKER)
        if (marker.isFile && marker.readText().trim() == stamp && File(target, MODEL_FILE).length() > 0L) {
            return target
        }
        return try {
            marker.delete()
            target.mkdirs()
            copyAssetDir(ASSET_ROOT, target)
            marker.writeText(stamp)
            Log.i(TAG, "voice files ready bytes=${File(target, MODEL_FILE).length()}")
            target
        } catch (e: Exception) {
            Log.w(TAG, "voice files could not be unpacked type=${e.javaClass.simpleName}")
            null
        }
    }

    private fun copyAssetDir(assetPath: String, destination: File) {
        val children = assets.list(assetPath).orEmpty()
        if (children.isEmpty()) {
            copyAssetFile(assetPath, destination)
            return
        }
        destination.mkdirs()
        for (child in children) {
            copyAssetDir("$assetPath/$child", File(destination, child))
        }
    }

    private fun copyAssetFile(assetPath: String, destination: File) {
        val temp = File(destination.parentFile, destination.name + ".part")
        assets.open(assetPath).use { input -> temp.outputStream().use { input.copyTo(it, 1 shl 16) } }
        if (destination.exists()) destination.delete()
        check(temp.renameTo(destination)) { "rename failed" }
    }

    companion object {
        private const val TAG = "JarvisVoice"
        const val ASSET_ROOT = "tts/kokoro"
        const val MODEL_FILE = "model.int8.onnx"
        const val VOICES_FILE = "voices.bin"
        const val TOKENS_FILE = "tokens.txt"
        const val ESPEAK_DIR = "espeak-ng-data"
        private const val READY_MARKER = ".ready"
    }
}
