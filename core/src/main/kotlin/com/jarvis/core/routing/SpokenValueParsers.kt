package com.jarvis.core.routing

import java.time.LocalTime

/**
 * Deterministic parsers for values people say in English, Hindi and Hinglish. They run on [normalizeUtterance] output
 * (lowercase, punctuation replaced by spaces, so "6:30" arrives as "6 30"). Devanagari digits are accepted.
 * They never guess beyond simple, documented rules; when unsure they return null and JARVIS asks.
 */
object SpokenTime {
    private val NUMBER = Regex("(?<![\\d])(\\d{1,2})(?: (\\d{2}))?(?![\\d])")
    private val AM = Regex("(^| )(am|a m|subah|savere|sawere|morning|सुबह|सवेरे)( |$)")
    private val PM = Regex("(^| )(pm|p m|evening|shaam|sham|शाम)( |$)")
    private val AFTERNOON = Regex("(^| )(afternoon|dopahar|dopehar|दोपहर)( |$)")
    private val NIGHT = Regex("(^| )(night|raat|rat|रात)( |$)")
    private val HALF_PAST = Regex("(^| )(saade|sade|saadhe|sadhe|साढ़े|साढे)( |$)")
    private val QUARTER_PAST = Regex("(^| )(sawa|sava|सवा)( |$)")
    private val QUARTER_TO = Regex("(^| )(paune|pone|पौने)( |$)")
    private val NOON = Regex("(^| )(noon|midday)( |$)")
    private val MIDNIGHT = Regex("(^| )midnight( |$)")

    /**
     * Returns "HH:mm" or null. Without am/pm or a part-of-day word, a 1–12 hour is taken as its next occurrence after
     * [now] (at 15:00, "6" means 18:00; at 22:00, "6" means 06:00).
     */
    fun parse(text: String, now: LocalTime): String? {
        val value = toAsciiDigits(text)
        if (MIDNIGHT.containsMatchIn(value)) return "00:00"
        val match = NUMBER.find(value) ?: return if (NOON.containsMatchIn(value)) "12:00" else null
        var hour = match.groupValues[1].toInt()
        var minute = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
        if (minute > 59) return null
        when {
            HALF_PAST.containsMatchIn(value) && minute == 0 -> minute = 30
            QUARTER_PAST.containsMatchIn(value) && minute == 0 -> minute = 15
            QUARTER_TO.containsMatchIn(value) && minute == 0 -> { hour -= 1; minute = 45; if (hour == 0) hour = 12 }
        }
        if (hour > 23) return null
        if (hour > 12 || hour == 0) return format(hour, minute)
        val resolved = when {
            AM.containsMatchIn(value) -> if (hour == 12) 0 else hour
            PM.containsMatchIn(value) || AFTERNOON.containsMatchIn(value) -> if (hour == 12) 12 else hour + 12
            NIGHT.containsMatchIn(value) -> when (hour) { 12 -> 0; in 7..11 -> hour + 12; else -> hour }
            else -> nextOccurrence(hour, minute, now)
        }
        return format(resolved, minute)
    }

    private fun nextOccurrence(hour12: Int, minute: Int, now: LocalTime): Int {
        val candidates = if (hour12 == 12) listOf(12, 0) else listOf(hour12, hour12 + 12)
        return candidates.minByOrNull { h ->
            val minutesFromNow = (h * 60 + minute) - (now.hour * 60 + now.minute)
            if (minutesFromNow > 0) minutesFromNow else minutesFromNow + 24 * 60
        }!!
    }

    private fun format(hour: Int, minute: Int) = "%02d:%02d".format(hour, minute)
}

object SpokenDuration {
    private const val MAX_SECONDS = 86_400
    private val PART = Regex(
        "(?<![\\p{L}\\p{M}\\d])(\\d+|a|an|one|ek|एक) ?(hours|hour|hrs|hr|ghante|ghanta|घंटे|घंटा|minutes|minute|mins|min|minat|मिनट|seconds|second|secs|sec|sekand|सेकंड)(?![\\p{L}])"
    )
    private val HALF_HOUR = Regex("(^| )(half an hour|half hour|aadha ghanta|adha ghanta|आधा घंटा)( |$)")
    private val HOUR_AND_HALF = Regex("(^| )(an hour and a half|one and a half hours|dedh ghanta|dedh ghante|डेढ़ घंटा|डेढ घंटा)( |$)")

    /** Returns whole seconds in 1..86 400, or null when no duration was said. */
    fun parse(text: String): Int? {
        var value = toAsciiDigits(text)
        var total = 0L
        // Fixed phrases are counted once and removed, so "half an hour" is not also read as "an hour".
        if (HOUR_AND_HALF.containsMatchIn(value)) { total += 5_400; value = HOUR_AND_HALF.replace(value, " ") }
        if (HALF_HOUR.containsMatchIn(value)) { total += 1_800; value = HALF_HOUR.replace(value, " ") }
        PART.findAll(value).forEach { match ->
            val amount = match.groupValues[1].toLongOrNull() ?: 1L
            total += amount * when (match.groupValues[2]) {
                "hours", "hour", "hrs", "hr", "ghante", "ghanta", "घंटे", "घंटा" -> 3_600L
                "minutes", "minute", "mins", "min", "minat", "मिनट" -> 60L
                else -> 1L
            }
            if (total > MAX_SECONDS) return null
        }
        return total.toInt().takeIf { it in 1..MAX_SECONDS }
    }

    /** "5 minutes", "1 hour and 30 minutes", "45 seconds". */
    fun describe(seconds: Int): String {
        require(seconds in 1..MAX_SECONDS) { "seconds out of range" }
        val hours = seconds / 3_600
        val minutes = (seconds % 3_600) / 60
        val secs = seconds % 60
        val parts = buildList {
            if (hours > 0) add(unit(hours, "hour"))
            if (minutes > 0) add(unit(minutes, "minute"))
            if (secs > 0) add(unit(secs, "second"))
        }
        return if (parts.size <= 1) parts.single() else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
    }

    private fun unit(n: Int, name: String) = if (n == 1) "1 $name" else "$n ${name}s"
}

/** Converts Devanagari digits (०–९) to ASCII so recogniser output in either script parses the same. */
fun toAsciiDigits(text: String): String = buildString(text.length) {
    text.forEach { c -> append(if (c in '०'..'९') ('0' + (c - '०')) else c) }
}
