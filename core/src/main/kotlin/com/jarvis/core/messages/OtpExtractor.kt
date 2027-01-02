package com.jarvis.core.messages

/**
 * Finds a one-time code in a message. Pure text logic; the caller decides where the text came from.
 *
 * A code is a run of 4 to 8 digits that is not part of a longer number, a money amount, a phone number, a date or a
 * time. A message must also look like it carries a code (it mentions OTP, code, PIN or the like) unless the digits are
 * the only number in a very short text. A wrong code is worse than none, so ambiguity returns null.
 */
object OtpExtractor {
    private val CUES = Regex(
        "\\b(otp|one[- ]?time|verification|verify|security code|passcode|pin|code|password|authenticat\\w*|login|log-in|sign[- ]?in)\\b|" +
            "ओटीपी|कोड|पिन|पासवर्ड|सत्यापन",
        RegexOption.IGNORE_CASE
    )
    private val DIGITS = Regex("(?<![\\d.,/:+])(\\d{4,8})(?![\\d])")
    private val MONEY_BEFORE = Regex("(rs\\.?|inr|usd|\\$|₹|€|£|amount|amt|balance|bal|rupees)\\s*$", RegexOption.IGNORE_CASE)
    private val MONEY_AFTER = Regex("^\\s*(rs\\b|inr\\b|usd\\b|rupees\\b|/-)", RegexOption.IGNORE_CASE)
    private val CARD_OR_ACCOUNT_BEFORE = Regex("(a/c|acct|account|card|ending|xx|x{2,}|\\*{2,}|ref\\.?|txn|id|no\\.?)\\s*[:#-]?\\s*$", RegexOption.IGNORE_CASE)

    fun extract(text: String): String? {
        if (text.isBlank() || !CUES.containsMatchIn(text)) return null
        val candidates = DIGITS.findAll(text).filter { match ->
            val code = match.groupValues[1]
            val before = text.substring(0, match.range.first)
            val after = text.substring(match.range.last + 1)
            !MONEY_BEFORE.containsMatchIn(before.takeLast(14)) &&
                !MONEY_AFTER.containsMatchIn(after.take(10)) &&
                !CARD_OR_ACCOUNT_BEFORE.containsMatchIn(before.takeLast(14)) &&
                !looksLikeYear(code, before, after)
        }.map { it.groupValues[1] }.toList()
        val distinct = candidates.distinct()
        return when {
            distinct.size == 1 -> distinct.first()
            distinct.isEmpty() -> null
            else -> {
                // Several candidates: prefer the one right after a cue word ("OTP is 482917"), else give up.
                val cued = Regex("(otp|code|pin|password|ओटीपी|कोड|पिन)\\D{0,14}?(\\d{4,8})(?!\\d)", RegexOption.IGNORE_CASE)
                    .find(text)?.groupValues?.get(2)
                cued?.takeIf { it in distinct }
            }
        }
    }

    private fun looksLikeYear(code: String, before: String, after: String): Boolean =
        code.length == 4 && code.toInt() in 1990..2100 &&
            (Regex("(\\d{1,2}[-/ ]|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w*\\.?[-/ ,]*$", RegexOption.IGNORE_CASE).containsMatchIn(before.takeLast(12)) ||
                Regex("^[-/ ]\\d{1,2}").containsMatchIn(after.take(4)))

    /** The code as separate digits with spaces, so a speech engine reads "4 8 2 9 1 7" and not "four hundred eighty-two thousand". */
    fun spoken(code: String): String = code.toCharArray().joinToString(" ")
}
