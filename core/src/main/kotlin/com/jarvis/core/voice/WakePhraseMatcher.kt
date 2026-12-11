package com.jarvis.core.voice

import java.util.Locale

/**
 * Wake-word behaviour as configuration with validated defaults (decision D-005, D-008).
 *
 * Detection works on recogniser transcripts: the assistant name must open the utterance, optionally
 * after a short greeting ("hey", "ok", "suno"), so that merely mentioning the name mid-sentence does not
 * wake JARVIS. Name spellings include common speech-recogniser variants and Devanagari.
 */
data class WakeWordSettings(
    /** Accepted spellings of the assistant name, matched as whole words after normalisation. */
    val assistantNames: List<String> = listOf("jarvis", "jarviss", "jervis", "jarvas", "jarwis", "जार्विस", "जारविस"),
    /** Words that may precede the name, such as "hey jarvis" or "ok jarvis". */
    val leadingWords: List<String> = listOf("hey", "hi", "hello", "ok", "okay", "oh", "yo", "suno", "arre", "arey", "हे", "सुनो"),
    /** Maximum number of [leadingWords] allowed before the name. */
    val maxLeadingWords: Int = 2,
    /** Pause between recognition sessions while waiting for the wake word. */
    val restartDelayMillis: Long = 250,
    /** Base back-off after a recogniser error; doubled for each consecutive error. */
    val errorBackoffMillis: Long = 1_000,
    /** Upper bound for the error back-off. */
    val maxErrorBackoffMillis: Long = 30_000,
    /** Consecutive recogniser errors after which wake listening stops and reports a failure. */
    val maxConsecutiveErrors: Int = 6,
    /** How long a detected wake waits for the app to take over the microphone before listening resumes. */
    val handoffTimeoutMillis: Long = 30_000,
    /** Quiet period after the app releases the microphone before wake listening resumes (avoids hearing JARVIS's own reply). */
    val resumeDelayMillis: Long = 1_200
) {
    init {
        require(assistantNames.isNotEmpty() && assistantNames.none { it.isBlank() }) { "assistantNames must contain non-blank names" }
        require(assistantNames.all { normalizeWakeToken(it) == it.lowercase(Locale.ROOT) && ' ' !in it }) {
            "assistantNames must be single words without punctuation"
        }
        require(leadingWords.none { it.isBlank() || ' ' in it }) { "leadingWords must be single words" }
        require(maxLeadingWords in 0..4) { "maxLeadingWords must be between 0 and 4" }
        require(restartDelayMillis in 0..10_000) { "restartDelayMillis must be between 0 and 10000" }
        require(errorBackoffMillis in 100..60_000) { "errorBackoffMillis must be between 100 and 60000" }
        require(maxErrorBackoffMillis >= errorBackoffMillis && maxErrorBackoffMillis <= 300_000) {
            "maxErrorBackoffMillis must be at least errorBackoffMillis and at most 300000"
        }
        require(maxConsecutiveErrors in 1..50) { "maxConsecutiveErrors must be between 1 and 50" }
        require(handoffTimeoutMillis in 1_000..300_000) { "handoffTimeoutMillis must be between 1000 and 300000" }
        require(resumeDelayMillis in 0..10_000) { "resumeDelayMillis must be between 0 and 10000" }
    }

    /**
     * Delay before the next recognition attempt after [consecutiveErrors] errors in a row,
     * or null when wake listening should stop because the recogniser keeps failing.
     */
    fun delayAfterErrors(consecutiveErrors: Int): Long? {
        require(consecutiveErrors >= 1) { "consecutiveErrors must be at least 1" }
        if (consecutiveErrors >= maxConsecutiveErrors) return null
        val shift = (consecutiveErrors - 1).coerceAtMost(20)
        return (errorBackoffMillis shl shift).coerceAtMost(maxErrorBackoffMillis)
    }
}

/** A detected wake phrase; [command] is whatever the speaker said after the name, possibly empty. */
data class WakeMatch(val command: String)

/** Finds the wake phrase in recogniser output. Pure and deterministic; never logs or stores transcripts. */
class WakePhraseMatcher(private val settings: WakeWordSettings = WakeWordSettings()) {
    private val names = settings.assistantNames.map { it.lowercase(Locale.ROOT) }.toSet()
    private val leading = settings.leadingWords.map { normalizeWakeToken(it) }.toSet()

    /** Checks recogniser alternatives in order and returns the first wake match. */
    fun match(candidates: List<String>): WakeMatch? = candidates.firstNotNullOfOrNull { match(it) }

    fun match(transcript: String): WakeMatch? {
        val words = transcript.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        val normalized = words.map { normalizeWakeToken(it) }
        var index = 0
        while (index < normalized.size && normalized[index].isEmpty()) index++
        var leadingCount = 0
        while (index < normalized.size && normalized[index] !in names) {
            val token = normalized[index]
            if (token.isEmpty()) { index++; continue }
            if (token !in leading || leadingCount >= settings.maxLeadingWords) return null
            leadingCount++
            index++
        }
        if (index >= normalized.size) return null
        val command = words.drop(index + 1)
            .joinToString(" ")
            .trimStart { it.isWhitespace() || it in LEADING_SEPARATORS }
            .trim()
        return WakeMatch(command)
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
        const val LEADING_SEPARATORS = ",.!?;:-–—।"
    }
}

/** Lowercases and removes Unicode punctuation/symbols; keeps letters, digits and combining marks (Devanagari). */
internal fun normalizeWakeToken(token: String): String =
    token.lowercase(Locale.ROOT).replace(PUNCTUATION_OR_SYMBOL, "")

private val PUNCTUATION_OR_SYMBOL = Regex("[\\p{P}\\p{S}]")
