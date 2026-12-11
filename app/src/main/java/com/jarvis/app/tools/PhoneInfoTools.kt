package com.jarvis.app.tools

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.text.format.Formatter
import com.jarvis.core.domain.ActionProposal
import com.jarvis.core.domain.ExecutionId
import com.jarvis.core.domain.ExecutionResult
import com.jarvis.core.domain.ExecutionStatus
import com.jarvis.core.domain.SideEffectState
import com.jarvis.core.domain.VerificationResult
import com.jarvis.core.domain.VerificationStatus
import com.jarvis.core.execution.CapabilityExecutor
import com.jarvis.core.execution.PostconditionVerifier
import com.jarvis.core.orchestration.ToolBinding
import com.jarvis.core.tools.ToolRegistry
import com.jarvis.core.tools.ToolSpec
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Batch A phone-information tools (SPECIALIST_MODELS_SPEC §4.1): read-only, no approval, no data leaves the phone.
 *
 * Each executor reads one value from Android; each verifier independently checks the value is plausible before the
 * reply may claim it. Outputs may contain personal content (calendar titles) only for the reply; they are never logged.
 */
class PhoneInfoTools(context: Context, private val catalog: ToolRegistry) {
    private val appContext = context.applicationContext

    fun bindings(): List<ToolBinding> = listOf(
        bind("get_time", ::readTime) { it.output["epoch_ms"]?.toLongOrNull()?.let { ms -> kotlin.math.abs(System.currentTimeMillis() - ms) < 60_000 } == true },
        bind("get_date", ::readDate) { it.output["iso_date"]?.let { iso -> runCatching { LocalDate.parse(iso) }.isSuccess } == true },
        bind("get_battery", ::readBattery) { it.output["percent"]?.toIntOrNull() in 0..100 },
        bind("get_storage", ::readStorage) {
            val free = it.output["free_bytes"]?.toLongOrNull()
            val total = it.output["total_bytes"]?.toLongOrNull()
            free != null && total != null && total > 0 && free in 0..total
        },
        bind("get_network", ::readNetwork) {
            it.output["reply_key"] == "ok_offline" || it.output["network"] in setOf("Wi-Fi", "mobile data", "ethernet", "a network")
        },
        bind("get_next_alarm", ::readNextAlarm) {
            it.output["reply_key"] == "ok_none" ||
                (it.output["trigger_ms"]?.toLongOrNull()?.let { ms -> ms > System.currentTimeMillis() - 60_000 } == true)
        },
        bind("get_today_events", ::readEvents, missingPermissions = { missing(Manifest.permission.READ_CALENDAR) }) {
            val count = it.output["count"]?.toIntOrNull()
            count != null && count >= 0 && (count == 0 || !it.output["first"].isNullOrBlank())
        }
    )

    /** True while the keyguard is showing; PERSONAL-tier replies are then redacted (ARCHITECTURE §6). */
    fun isDeviceLocked(): Boolean = appContext.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun bind(
        name: String,
        read: (ActionProposal) -> Map<String, String>,
        missingPermissions: () -> Set<String> = { emptySet() },
        plausible: (ExecutionResult) -> Boolean
    ): ToolBinding {
        val spec: ToolSpec = requireNotNull(catalog.find(name)) { "Tool $name is not declared in the catalogue" }
        return ToolBinding(
            spec = spec,
            executor = CapabilityExecutor { proposal, _, _ ->
                val output = read(proposal)
                ExecutionResult(ExecutionId(UUID.randomUUID().toString()), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED, output)
            },
            verifier = PostconditionVerifier { proposal, result ->
                val ok = result.status == ExecutionStatus.SUCCEEDED && plausible(result)
                VerificationResult(
                    status = if (ok) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                    expectedPostcondition = proposal.expectedPostcondition,
                    observedFacts = if (ok) listOf("$name returned a value within its valid range.") else emptyList(),
                    evidenceIds = emptySet(),
                    explanation = if (ok) "Value read from Android and range-checked." else "The value read from Android was missing or out of range."
                )
            },
            missingPermissions = missingPermissions
        )
    }

    private fun missing(vararg permissions: String): Set<String> =
        permissions.filter { appContext.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toSet()

    private fun readTime(proposal: ActionProposal): Map<String, String> {
        val now = System.currentTimeMillis()
        return mapOf("time" to DateFormat.getTimeFormat(appContext).format(Date(now)), "epoch_ms" to now.toString())
    }

    private fun readDate(proposal: ActionProposal): Map<String, String> {
        val today = LocalDate.now()
        return mapOf("date" to today.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault())), "iso_date" to today.toString())
    }

    private fun readBattery(proposal: ActionProposal): Map<String, String> {
        val manager = appContext.getSystemService(BatteryManager::class.java) ?: return emptyMap()
        val percent = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (percent == Int.MIN_VALUE) return emptyMap()
        return buildMap {
            put("percent", percent.toString())
            if (manager.isCharging) put("reply_key", "ok_charging")
        }
    }

    private fun readStorage(proposal: ActionProposal): Map<String, String> {
        val stat = StatFs(Environment.getDataDirectory().path)
        val free = stat.availableBytes
        val total = stat.totalBytes
        return mapOf(
            "free" to Formatter.formatShortFileSize(appContext, free),
            "total" to Formatter.formatShortFileSize(appContext, total),
            "free_bytes" to free.toString(),
            "total_bytes" to total.toString()
        )
    }

    private fun readNetwork(proposal: ActionProposal): Map<String, String> {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return emptyMap()
        val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities)
            ?: return mapOf("reply_key" to "ok_offline")
        val network = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "a network"
        }
        return mapOf("network" to network)
    }

    private fun readNextAlarm(proposal: ActionProposal): Map<String, String> {
        val alarm = appContext.getSystemService(AlarmManager::class.java)?.nextAlarmClock
            ?: return mapOf("reply_key" to "ok_none")
        val trigger = alarm.triggerTime
        return mapOf("when" to describeMoment(trigger), "trigger_ms" to trigger.toString())
    }

    private fun readEvents(proposal: ActionProposal): Map<String, String> {
        val day = proposal.arguments["day"] ?: "today"
        val zone = ZoneId.systemDefault()
        val date = if (day == "tomorrow") LocalDate.now().plusDays(1) else LocalDate.now()
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, end)
        }.build()
        val projection = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY)
        val events = mutableListOf<Triple<String, Long, Boolean>>()
        appContext.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { cursor ->
            while (cursor.moveToNext() && events.size < MAX_EVENTS) {
                val title = cursor.getString(0)?.trim().orEmpty().ifBlank { "Untitled event" }.take(MAX_TITLE_CHARS)
                events += Triple(title, cursor.getLong(1), cursor.getInt(2) == 1)
            }
        } ?: return emptyMap()
        if (events.isEmpty()) return mapOf("count" to "0", "day" to day, "reply_key" to "ok_none")
        val (title, begin, allDay) = events.first()
        val first = if (allDay) "$title, all day" else "$title at ${DateFormat.getTimeFormat(appContext).format(Date(begin))}"
        return buildMap {
            put("count", events.size.toString())
            put("day", day)
            put("first", first)
            if (events.size == 1) put("reply_key", "ok_one")
        }
    }

    private fun describeMoment(epochMillis: Long): String {
        val zone = ZoneId.systemDefault()
        val date = java.time.Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
        val time = DateFormat.getTimeFormat(appContext).format(Date(epochMillis))
        val today = LocalDate.now(zone)
        return when (date) {
            today -> "at $time today"
            today.plusDays(1) -> "at $time tomorrow"
            else -> "on ${date.format(DateTimeFormatter.ofPattern("EEEE", Locale.getDefault()))} at $time"
        }
    }

    private companion object {
        const val MAX_EVENTS = 50
        const val MAX_TITLE_CHARS = 60
    }
}
