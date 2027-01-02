package com.jarvis.app.tools

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import com.jarvis.app.messages.NotificationStore
import com.jarvis.core.domain.ActionProposal
import com.jarvis.core.domain.ExecutionId
import com.jarvis.core.domain.ExecutionResult
import com.jarvis.core.domain.ExecutionStatus
import com.jarvis.core.domain.SideEffectState
import com.jarvis.core.domain.VerificationResult
import com.jarvis.core.domain.VerificationStatus
import com.jarvis.core.execution.CapabilityExecutor
import com.jarvis.core.execution.PostconditionVerifier
import com.jarvis.core.messages.InboundMessage
import com.jarvis.core.messages.MessageSpeech
import com.jarvis.core.messages.OtpExtractor
import com.jarvis.core.orchestration.ToolBinding
import com.jarvis.core.tools.ToolRegistry
import java.util.Locale
import java.util.UUID

/**
 * Read-only messaging tools: new text messages, the latest one-time code, and recent notifications.
 *
 * Message text is read from Android only for the reply and is never logged, stored or sent anywhere. Codes are spoken
 * digit by digit. Whether a code may be spoken while the phone is locked is the owner's setting (D-013), applied by the
 * reply composer, not here.
 */
class MessageTools(context: Context, private val catalog: ToolRegistry) {
    private val appContext = context.applicationContext

    fun bindings(): List<ToolBinding> = listOf(
        bind("read_messages", ::readMessages, smsPermission = true) { result ->
            val count = result.output["count"]?.toIntOrNull()
            count != null && count >= 0 && (count == 0 || !result.output["spoken"].isNullOrBlank())
        },
        bind("get_otp", ::readOtp, smsPermission = true) { result ->
            result.output["reply_key"] == "ok_none" || result.output["code_length"]?.toIntOrNull() in 4..8
        },
        bind("read_notifications", ::readNotifications, smsPermission = false) { result ->
            result.output["reply_key"] == "no_access" ||
                (result.output["count"]?.toIntOrNull()?.let { it >= 0 } == true &&
                    (result.output["count"] == "0" || !result.output["spoken"].isNullOrBlank()))
        }
    )

    private fun bind(
        name: String,
        read: (ActionProposal) -> Map<String, String>,
        smsPermission: Boolean,
        plausible: (ExecutionResult) -> Boolean
    ): ToolBinding {
        val spec = requireNotNull(catalog.find(name)) { "Tool $name is not declared in the catalogue" }
        return ToolBinding(
            spec = spec,
            executor = CapabilityExecutor { proposal, _, _ ->
                val output = runCatching { read(proposal) }.getOrDefault(emptyMap())
                ExecutionResult(ExecutionId(UUID.randomUUID().toString()), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED, output)
            },
            verifier = PostconditionVerifier { proposal, result ->
                val ok = result.status == ExecutionStatus.SUCCEEDED && plausible(result)
                VerificationResult(
                    status = if (ok) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                    expectedPostcondition = proposal.expectedPostcondition,
                    observedFacts = if (ok) listOf("$name returned a plausible result.") else emptyList(),
                    evidenceIds = emptySet(),
                    explanation = if (ok) "Read from Android and sanity-checked." else "The result was missing or malformed."
                )
            },
            missingPermissions = {
                if (smsPermission && appContext.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
                    setOf(Manifest.permission.READ_SMS) else emptySet()
            }
        )
    }

    // ---- read_messages ----

    private fun readMessages(proposal: ActionProposal): Map<String, String> {
        val now = System.currentTimeMillis()
        val filter = proposal.arguments["from"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val unread = queryInbox(limit = 30, sinceMillis = now - MESSAGE_WINDOW_MS, unreadOnly = true)
            .filter { filter == null || it.sender.lowercase(Locale.ROOT).contains(filter) }
        if (unread.isEmpty()) return mapOf("count" to "0", "reply_key" to "ok_none")
        return mapOf("count" to unread.size.toString(), "spoken" to MessageSpeech.summary(unread, now))
    }

    // ---- get_otp ----

    private fun readOtp(proposal: ActionProposal): Map<String, String> {
        val now = System.currentTimeMillis()
        val since = now - OTP_WINDOW_MS
        val candidates = (queryInbox(limit = 15, sinceMillis = since, unreadOnly = false) +
            NotificationStore.recent().filter { it.receivedAtMillis >= since })
            .sortedByDescending { it.receivedAtMillis }
        for (message in candidates) {
            val code = OtpExtractor.extract(message.body) ?: continue
            return mapOf(
                "code" to OtpExtractor.spoken(code),
                "code_length" to code.length.toString(),
                "sender" to MessageSpeech.sender(message.sender),
                "ago" to MessageSpeech.ago(now, message.receivedAtMillis)
            )
        }
        return mapOf("reply_key" to "ok_none")
    }

    // ---- read_notifications ----

    private fun readNotifications(proposal: ActionProposal): Map<String, String> {
        if (!NotificationStore.listenerConnected) return mapOf("reply_key" to "no_access")
        val now = System.currentTimeMillis()
        val recent = NotificationStore.recent(limit = 10)
        if (recent.isEmpty()) return mapOf("count" to "0", "reply_key" to "ok_none")
        return mapOf("count" to recent.size.toString(), "spoken" to MessageSpeech.summary(recent, now, limit = 4, noun = "notification"))
    }

    // ---- SMS inbox ----

    private fun queryInbox(limit: Int, sinceMillis: Long, unreadOnly: Boolean): List<InboundMessage> {
        if (appContext.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val selection = buildString {
            append("${Telephony.Sms.DATE} > ?")
            if (unreadOnly) append(" AND ${Telephony.Sms.READ} = 0")
        }
        val cursor = appContext.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            selection,
            arrayOf(sinceMillis.toString()),
            "${Telephony.Sms.DATE} DESC LIMIT $limit"
        ) ?: return emptyList()
        return cursor.use {
            val address = it.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val body = it.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val date = it.getColumnIndexOrThrow(Telephony.Sms.DATE)
            buildList {
                while (it.moveToNext()) {
                    add(InboundMessage(it.getString(address).orEmpty(), it.getString(body).orEmpty(), it.getLong(date)))
                }
            }
        }
    }

    private companion object {
        const val OTP_WINDOW_MS = 10 * 60_000L
        const val MESSAGE_WINDOW_MS = 3 * 24 * 3_600_000L
    }
}
