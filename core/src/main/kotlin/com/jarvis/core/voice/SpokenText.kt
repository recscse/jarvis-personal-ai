package com.jarvis.core.voice

/**
 * Turns model/markdown text into text that sounds natural when read aloud.
 *
 * Text-to-speech engines read formatting literally ("asterisk asterisk bold asterisk asterisk"), which is one of the
 * biggest reasons a voice sounds robotic. This only removes formatting; it never rewrites or adds content.
 */
object SpokenText {
    private val FENCED_CODE = Regex("```[\\s\\S]*?```")
    private val INLINE_CODE = Regex("`([^`]*)`")
    private val MARKDOWN_LINK = Regex("\\[([^\\]]+)]\\((?:[^)]*)\\)")
    private val BARE_URL = Regex("https?://\\S+")
    private val LIST_MARKER = Regex("(?m)^\\s*(?:[-*•–]\\s+)")
    private val HEADING_OR_QUOTE = Regex("(?m)^\\s*(?:#{1,6}|>)+\\s*")
    private val EMPHASIS = Regex("[*_~]{1,3}")
    private val SYMBOLS = Regex("[\\p{So}\\p{Sk}\\uFE0F\\u200D]")
    private val WHITESPACE = Regex("\\s+")

    fun clean(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(FENCED_CODE, " ")
            .replace(INLINE_CODE, "$1")
            .replace(MARKDOWN_LINK, "$1")
            .replace(BARE_URL, "link")
            .replace(LIST_MARKER, "")
            .replace(HEADING_OR_QUOTE, "")
            .replace(EMPHASIS, "")
            .replace(SYMBOLS, "")
            .replace(WHITESPACE, " ")
            .trim()
    }
}

/**
 * Splits a growing (cumulative) reply into speakable sentences so speech can start after the first sentence
 * instead of after the whole answer. Call [feed] with the full text so far each time it grows and [finish] once with
 * the final text; each call returns only sentences not returned before.
 *
 * A sentence ends at `.`, `!`, `?`, `।` or `…` followed by whitespace (so "3.5" and "v1.2" are not split), or at a line
 * break. Fragments shorter than [minChunkChars] are merged with the next sentence so speech does not stutter.
 */
class SpokenSentenceStream(private val minChunkChars: Int = 24) {
    init {
        require(minChunkChars in 1..400) { "minChunkChars must be between 1 and 400" }
    }

    private var consumed = 0

    fun feed(cumulative: String): List<String> = drain(cumulative, final = false)

    fun finish(cumulative: String): List<String> = drain(cumulative, final = true)

    private fun drain(cumulative: String, final: Boolean): List<String> {
        // The text was replaced rather than extended: start over rather than skip speech.
        if (consumed > cumulative.length) consumed = 0
        val out = mutableListOf<String>()
        var start = consumed
        var cursor = consumed
        while (cursor < cumulative.length) {
            val ch = cumulative[cursor]
            if (ch in TERMINATORS || ch == '\n') {
                var end = cursor + 1
                while (end < cumulative.length && cumulative[end] in TRAILING) end++
                val atEnd = end >= cumulative.length
                val confirmed = ch == '\n' || (!atEnd && cumulative[end].isWhitespace()) || (final && atEnd)
                if (confirmed) {
                    val candidate = SpokenText.clean(cumulative.substring(start, end))
                    if (candidate.length >= minChunkChars || (final && atEnd)) {
                        if (candidate.isNotEmpty()) out.add(candidate)
                        start = end
                        consumed = end
                    }
                    cursor = end
                    continue
                }
            }
            cursor++
        }
        if (final) {
            val rest = SpokenText.clean(cumulative.substring(start))
            if (rest.isNotEmpty()) out.add(rest)
            consumed = cumulative.length
        }
        return out
    }

    private companion object {
        val TERMINATORS = setOf('.', '!', '?', '।', '…')
        val TRAILING = setOf('"', '\'', ')', ']', '”', '’', '.', '!', '?')
    }
}
