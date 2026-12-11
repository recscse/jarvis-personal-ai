package com.jarvis.app.tools

import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.Settings
import android.text.format.DateFormat
import com.jarvis.core.domain.ExecutionId
import com.jarvis.core.domain.ExecutionResult
import com.jarvis.core.domain.ExecutionStatus
import com.jarvis.core.domain.SideEffectState
import com.jarvis.core.domain.VerificationResult
import com.jarvis.core.domain.VerificationStatus
import com.jarvis.core.execution.CapabilityExecutor
import com.jarvis.core.execution.PostconditionVerifier
import com.jarvis.core.orchestration.ToolBinding
import com.jarvis.core.orchestration.ToolPreparation
import com.jarvis.core.routing.SpokenDuration
import com.jarvis.core.tools.AppNameResolver
import com.jarvis.core.tools.AppResolution
import com.jarvis.core.tools.InstalledApp
import com.jarvis.core.tools.ToolRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Batch B phone-control tools (SPECIALIST_MODELS_SPEC §4.2): reversible local actions, no approval.
 *
 * Executors report `SideEffectState.CONFIRMED` when Android accepted the request; verifiers then read the result back
 * where Android allows it (next alarm, torch state) and otherwise return INCONCLUSIVE, so the reply says the request
 * was made rather than claiming success. Only standard intents and public APIs are used — no Accessibility automation.
 */
class PhoneControlTools(
    context: Context,
    private val catalog: ToolRegistry,
    private val resolver: AppNameResolver = AppNameResolver()
) {
    private val appContext = context.applicationContext

    fun bindings(): List<ToolBinding> = listOf(openApp(), setAlarm(), setTimer(), torch(), openSettings())

    // ---- open_app ----

    private fun openApp() = ToolBinding(
        spec = spec("open_app"),
        prepare = { call ->
            val spoken = call.arguments.getValue("app")
            when (val resolution = resolver.resolve(spoken, launchableApps())) {
                is AppResolution.Match -> ToolPreparation.Ready(call.copy(arguments = mapOf("app" to resolution.app.label)))
                is AppResolution.Ambiguous -> ToolPreparation.Clarify("app", "Which one: ${spokenList(resolution.options.map { it.label })}?")
                AppResolution.NotFound -> ToolPreparation.Decline("I couldn't find an app called $spoken.")
            }
        },
        executor = CapabilityExecutor { proposal, _, _ ->
            val label = proposal.arguments.getValue("app")
            val app = launchableApps().firstOrNull { it.label == label }
            val intent = app?.let { appContext.packageManager.getLaunchIntentForPackage(it.id) }
                ?: return@CapabilityExecutor failed("not_found", "app" to label)
            start(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "app" to label)
        },
        // Confirming which app is in the foreground needs usage access, which JARVIS does not request.
        verifier = inconclusive("Android accepted the launch request; the foreground app is not read back.")
    )

    private fun launchableApps(): List<InstalledApp> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = appContext.packageManager
        return pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != appContext.packageName }
            .map { InstalledApp(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.id }
    }

    // ---- set_alarm ----

    private fun setAlarm() = ToolBinding(
        spec = spec("set_alarm"),
        executor = CapabilityExecutor { proposal, _, _ ->
            val (hour, minute) = proposal.arguments.getValue("time").split(':').map { it.toInt() }
            val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, hour)
                .putExtra(AlarmClock.EXTRA_MINUTES, minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            proposal.arguments["label"]?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
            start(intent, "time" to displayTime(hour, minute), "hour" to hour.toString(), "minute" to minute.toString(),
                failureKey = "no_clock")
        },
        verifier = PostconditionVerifier { proposal, result ->
            val hour = result.output["hour"]?.toIntOrNull()
            val minute = result.output["minute"]?.toIntOrNull()
            // The clock app writes the alarm asynchronously; read the next alarm back for a short while.
            val matched = hour != null && minute != null && withTimeoutOrNull(ALARM_READ_BACK_MS) {
                while (!nextAlarmIs(hour, minute)) delay(250)
                true
            } == true
            VerificationResult(
                status = if (matched) VerificationStatus.VERIFIED else VerificationStatus.INCONCLUSIVE,
                expectedPostcondition = proposal.expectedPostcondition,
                observedFacts = if (matched) listOf("Android's next alarm clock matches the requested time.") else emptyList(),
                evidenceIds = emptySet(),
                // An earlier existing alarm also makes the read-back inconclusive; the reply then says "asked".
                explanation = if (matched) "Next alarm read back." else "The next alarm did not match within the read-back window."
            )
        }
    )

    private fun nextAlarmIs(hour: Int, minute: Int): Boolean {
        val trigger = appContext.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime ?: return false
        val time = Instant.ofEpochMilli(trigger).atZone(ZoneId.systemDefault())
        return time.hour == hour && time.minute == minute
    }

    // ---- set_timer ----

    private fun setTimer() = ToolBinding(
        spec = spec("set_timer"),
        executor = CapabilityExecutor { proposal, _, _ ->
            val seconds = proposal.arguments.getValue("seconds").toInt()
            val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            start(intent, "duration" to SpokenDuration.describe(seconds), failureKey = "no_clock")
        },
        // Android has no public API to read running timers.
        verifier = inconclusive("Android accepted the timer request; running timers cannot be read back.")
    )

    // ---- torch ----

    private fun torch() = ToolBinding(
        spec = spec("torch"),
        executor = CapabilityExecutor { proposal, _, _ ->
            val on = proposal.arguments.getValue("on") == "true"
            val camera = appContext.getSystemService(CameraManager::class.java) ?: return@CapabilityExecutor failed("no_torch")
            val id = torchCameraId(camera) ?: return@CapabilityExecutor failed("no_torch")
            try {
                camera.setTorchMode(id, on)
                succeeded("state" to if (on) "on" else "off", "camera_id" to id, "on" to on.toString())
            } catch (error: CameraAccessException) {
                failed("busy")
            } catch (error: IllegalArgumentException) {
                failed("no_torch")
            }
        },
        verifier = PostconditionVerifier { proposal, result ->
            val camera = appContext.getSystemService(CameraManager::class.java)
            val id = result.output["camera_id"]
            val wanted = result.output["on"] == "true"
            val observed = if (camera != null && id != null) torchState(camera, id, wanted) else null
            VerificationResult(
                status = when (observed) { wanted -> VerificationStatus.VERIFIED; null -> VerificationStatus.INCONCLUSIVE; else -> VerificationStatus.NOT_VERIFIED },
                expectedPostcondition = proposal.expectedPostcondition,
                observedFacts = observed?.let { listOf("Torch reported ${if (it) "on" else "off"}.") } ?: emptyList(),
                evidenceIds = emptySet(),
                explanation = "Torch state read back through CameraManager.TorchCallback."
            )
        }
    )

    private fun torchCameraId(camera: CameraManager): String? = camera.cameraIdList.firstOrNull { id ->
        val characteristics = camera.getCameraCharacteristics(id)
        characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
            characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
    } ?: camera.cameraIdList.firstOrNull { camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }

    /** Waits briefly for the torch to report [wanted]; returns the last reported state, or null if none arrived. */
    private suspend fun torchState(camera: CameraManager, id: String, wanted: Boolean): Boolean? {
        var last: Boolean? = null
        val reached = withTimeoutOrNull(TORCH_READ_BACK_MS) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        if (cameraId != id) return
                        last = enabled
                        if (enabled == wanted && continuation.isActive) {
                            camera.unregisterTorchCallback(this)
                            continuation.resume(true)
                        }
                    }
                }
                camera.registerTorchCallback(callback, Handler(Looper.getMainLooper()))
                continuation.invokeOnCancellation { camera.unregisterTorchCallback(callback) }
            }
        }
        return if (reached == true) wanted else last
    }

    // ---- open_settings ----

    private fun openSettings() = ToolBinding(
        spec = spec("open_settings"),
        executor = CapabilityExecutor { proposal, _, _ ->
            val page = proposal.arguments.getValue("page")
            val action = SETTINGS_ACTIONS[page] ?: return@CapabilityExecutor failed(null)
            start(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "page" to (SETTINGS_NAMES[page] ?: page))
        },
        verifier = inconclusive("Android accepted the settings request; the visible screen is not read back.")
    )

    // ---- helpers ----

    private fun spec(name: String) = requireNotNull(catalog.find(name)) { "Tool $name is not declared in the catalogue" }

    private fun start(intent: Intent, vararg output: Pair<String, String>, failureKey: String? = null): ExecutionResult = try {
        appContext.startActivity(intent)
        succeeded(*output)
    } catch (error: ActivityNotFoundException) {
        failed(failureKey, *output)
    } catch (error: SecurityException) {
        failed(failureKey, *output)
    }

    private fun succeeded(vararg output: Pair<String, String>) = ExecutionResult(
        ExecutionId(UUID.randomUUID().toString()), ExecutionStatus.SUCCEEDED, SideEffectState.CONFIRMED, mapOf(*output)
    )

    private fun failed(replyKey: String?, vararg output: Pair<String, String>) = ExecutionResult(
        ExecutionId(UUID.randomUUID().toString()), ExecutionStatus.FAILED, SideEffectState.NOT_STARTED,
        buildMap { putAll(output); replyKey?.let { put("reply_key", it) } },
        errorCode = replyKey?.uppercase() ?: "START_FAILED"
    )

    private fun inconclusive(explanation: String) = PostconditionVerifier { proposal, _ ->
        VerificationResult(VerificationStatus.INCONCLUSIVE, proposal.expectedPostcondition, emptyList(), emptySet(), explanation)
    }

    private fun displayTime(hour: Int, minute: Int): String {
        val calendar = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute) }
        return DateFormat.getTimeFormat(appContext).format(calendar.time)
    }

    private fun spokenList(items: List<String>): String =
        if (items.size <= 1) items.joinToString() else items.dropLast(1).joinToString(", ") + " or " + items.last()

    private companion object {
        const val ALARM_READ_BACK_MS = 3_000L
        const val TORCH_READ_BACK_MS = 1_500L
        val SETTINGS_ACTIONS = mapOf(
            "wifi" to Settings.ACTION_WIFI_SETTINGS,
            "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "display" to Settings.ACTION_DISPLAY_SETTINGS,
            "sound" to Settings.ACTION_SOUND_SETTINGS,
            "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
            "apps" to Settings.ACTION_APPLICATION_SETTINGS
        )
        val SETTINGS_NAMES = mapOf(
            "wifi" to "Wi-Fi", "bluetooth" to "Bluetooth", "display" to "display", "sound" to "sound",
            "battery" to "battery", "apps" to "app"
        )
    }
}
