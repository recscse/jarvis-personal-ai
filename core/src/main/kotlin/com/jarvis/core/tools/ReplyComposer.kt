package com.jarvis.core.tools

import com.jarvis.core.domain.ExecutionResult
import com.jarvis.core.domain.ExecutionStatus
import com.jarvis.core.domain.VerificationResult
import com.jarvis.core.domain.VerificationStatus

/**
 * Builds the spoken/on-screen reply for a tool turn from the verified result, using the tool's templates.
 * No model is involved, so the reply cannot claim more than the verifier established:
 *
 * - VERIFIED → the executor's `reply_key` template, else "ok" (falls back to "requested" if the tool has no "ok").
 * - INCONCLUSIVE after a successful execution → "requested" (never "ok").
 * - Anything else → a generic failure line.
 * - PERSONAL/SECRET tools while the phone is locked → the "locked" template, or a generic "unlock" line.
 *
 * Placeholders `{name}` are filled from executor output; if any is missing the reply degrades to a safe generic line
 * ("Done." when verified) rather than speaking a raw template.
 */
class ReplyComposer(
    private val failureReply: String = "Sorry, I couldn't do that.",
    private val doneReply: String = "Done.",
    private val requestedFallback: String = "I've asked your phone to do that, but I couldn't confirm it.",
    private val unlockReply: String = "Please unlock your phone to hear that.",
    /**
     * Owner choice D-013: when true, SECRET-tier replies (a one-time code read on explicit request) are still spoken
     * while the phone is locked. Default false, which keeps every restricted reply behind the lock.
     */
    private val speakSecretWhenLocked: () -> Boolean = { false }
) {
    fun compose(spec: ToolSpec, execution: ExecutionResult, verification: VerificationResult, deviceLocked: Boolean): String {
        val succeeded = execution.status == ExecutionStatus.SUCCEEDED
        val restricted = spec.lockTier == LockTier.PERSONAL || (spec.lockTier == LockTier.SECRET && !speakSecretWhenLocked())
        if (deviceLocked && restricted) {
            if (!succeeded || verification.status != VerificationStatus.VERIFIED) return failureReply
            return spec.replyTemplates[ToolSpec.LOCKED]?.let { fill(it, execution.output) } ?: unlockReply
        }
        val templates = spec.replyTemplates
        return when {
            succeeded && verification.status == VerificationStatus.VERIFIED -> {
                val key = execution.output[REPLY_KEY]?.takeIf { it in templates && it != ToolSpec.LOCKED }
                val template = key?.let(templates::get) ?: templates[ToolSpec.OK] ?: templates[ToolSpec.REQUESTED]
                template?.let { fill(it, execution.output) } ?: doneReply
            }
            succeeded && verification.status == VerificationStatus.INCONCLUSIVE ->
                templates[ToolSpec.REQUESTED]?.let { fill(it, execution.output) } ?: requestedFallback
            // A failed tool may name a specific explanation, e.g. "not_found" → "I couldn't find an app called X."
            else -> execution.output[REPLY_KEY]
                ?.takeIf { it in templates && it !in SUCCESS_KEYS && !it.startsWith("clarify_") }
                ?.let { templates[it] }
                ?.let { fill(it, execution.output) }
                ?: failureReply
        }
    }

    /** Reply for a clarify proposal, e.g. "For what time?". */
    fun clarify(call: ToolCall.Clarify): String =
        call.spec.replyTemplates["clarify_${call.missingArgument}"]
            ?: "I need one more detail: ${call.spec.arg(call.missingArgument)?.description ?: call.missingArgument}."

    private fun fill(template: String, values: Map<String, String>): String? {
        var missing = false
        val filled = PLACEHOLDER.replace(template) { match ->
            values[match.groupValues[1]]?.takeIf { it.isNotBlank() } ?: run { missing = true; "" }
        }
        return if (missing) null else filled
    }

    companion object {
        /** Executor output key selecting a specific template, e.g. "ok_charging". */
        const val REPLY_KEY = "reply_key"
        private val PLACEHOLDER = Regex("\\{([a-z][a-z0-9_]*)\\}")
        private val SUCCESS_KEYS = setOf(ToolSpec.OK, ToolSpec.REQUESTED, ToolSpec.LOCKED)
    }
}
