package com.jarvis.app.asr

import org.json.JSONArray
import org.json.JSONObject

/** What the recogniser said so far, built from TinyASR's event stream (commit / partial / replace / eou). */
class TinyAsrTranscript {
    private val committed = ArrayList<Word>()
    private var partial: List<Word> = emptyList()
    /** Probability from the last end-of-turn event; above 0.5 the sentence ended. */
    var lastEouProbability: Float = 0f
        private set
    var endOfTurn: Boolean = false
        private set

    private data class Word(val text: String, val join: Boolean)

    /** Feeds one JSON event array (may be null or empty). Returns true if the visible text changed. */
    fun apply(json: String?): Boolean {
        if (json.isNullOrBlank()) return false
        val before = text()
        val events = try { JSONArray(json) } catch (_: Exception) { return false }
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            when (event.optString("type")) {
                "commit" -> { committed += words(event.optJSONArray("words")); partial = emptyList() }
                "partial" -> partial = words(event.optJSONArray("open")) + words(event.optJSONArray("tail"))
                "replace" -> { committed.clear(); committed += words(event.optJSONArray("words")); partial = emptyList() }
                "eou" -> {
                    lastEouProbability = event.optDouble("p", 0.0).toFloat()
                    if (lastEouProbability > 0.5f) endOfTurn = true
                }
            }
        }
        return text() != before
    }

    fun hasSpeech(): Boolean = committed.isNotEmpty() || partial.isNotEmpty()

    /** Final words only. */
    fun finalText(): String = join(committed)

    /** Final words followed by the not-yet-final tail, for the live caption. */
    fun text(): String = join(committed + partial)

    private fun words(array: JSONArray?): List<Word> {
        if (array == null) return emptyList()
        val out = ArrayList<Word>(array.length())
        for (i in 0 until array.length()) {
            val word: JSONObject = array.optJSONObject(i) ?: continue
            val text = word.optString("text")
            if (text.isNotEmpty()) out += Word(text, word.optBoolean("join", false))
        }
        return out
    }

    private fun join(words: List<Word>): String {
        val builder = StringBuilder()
        words.forEachIndexed { index, word ->
            if (index > 0 && !word.join) builder.append(' ')
            builder.append(word.text)
        }
        return builder.toString().trim()
    }
}
