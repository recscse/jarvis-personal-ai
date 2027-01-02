package com.jarvis.core.messages

import com.jarvis.core.voice.SpokenText

/** One received message, from SMS or a notification. Lives in memory only; never persisted by JARVIS. */
data class InboundMessage(
    val sender: String,
    val body: String,
    val receivedAtMillis: Long,
    val source: String = "sms"
)

/** Turns messages into short spoken lines. Pure, so it is unit tested. */
object MessageSpeech {
    const val MAX_BODY_CHARS = 220

    /** "a couple of minutes ago" style age, in plain words. */
    fun ago(nowMillis: Long, thenMillis: Long): String {
        val minutes = ((nowMillis - thenMillis) / 60_000L).coerceAtLeast(0)
        return when {
            minutes < 1 -> "just now"
            minutes == 1L -> "a minute ago"
            minutes < 60 -> "$minutes minutes ago"
            minutes < 120 -> "an hour ago"
            minutes < 24 * 60 -> "${minutes / 60} hours ago"
            minutes < 48 * 60 -> "yesterday"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    /** A sender like "VM-HDFCBK" or "+919812345678" is read as letters/digits, not as a word. */
    fun sender(raw: String): String {
        val name = raw.trim()
        if (name.isEmpty()) return "an unknown sender"
        val digits = name.filter { it.isDigit() }
        return when {
            name.startsWith("+") || (digits.length >= 8 && digits.length >= name.length - 2) ->
                digits.takeLast(10).chunked(1).joinToString(" ")
            Regex("^[A-Za-z]{2}-[A-Za-z0-9]{3,8}$").matches(name) -> name.substringAfter('-').let { id -> id.toCharArray().joinToString(" ") }
            else -> name
        }
    }

    fun oneLine(message: InboundMessage): String {
        val body = SpokenText.clean(message.body).take(MAX_BODY_CHARS).trim()
        return "From ${sender(message.sender)}: $body"
    }

    /** "You have 3 messages. First, from …: … Next, from …" (at most [limit] read out). [noun] is "message" or "notification". */
    fun summary(messages: List<InboundMessage>, nowMillis: Long, limit: Int = 3, noun: String = "message"): String {
        if (messages.isEmpty()) return ""
        val shown = messages.take(limit)
        val head = if (messages.size == 1) "You have one $noun." else "You have ${messages.size} ${noun}s."
        val lines = shown.mapIndexed { index, m ->
            val lead = when (index) { 0 -> "First, "; else -> "Next, " }
            lead + oneLine(m).replaceFirstChar { it.lowercase() } + " " + ago(nowMillis, m.receivedAtMillis) + "."
        }
        val tail = if (messages.size > shown.size) " There are ${messages.size - shown.size} more on your screen." else ""
        return (listOf(head) + lines).joinToString(" ") + tail
    }
}
