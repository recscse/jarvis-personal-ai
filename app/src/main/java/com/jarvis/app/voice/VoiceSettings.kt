package com.jarvis.app.voice

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Voice behaviour as configuration with validated defaults (decision D-005).
 * Defaults aim for a calm, clear assistant voice; they are not tied to any real person's voice (D-003).
 */
data class VoiceSettings(
    /** Preferred offline voice locales, best first, used when the device language is English. */
    val preferredVoiceLocales: List<String> = listOf("en-GB", "en-IN", "en-US"),
    /** Optional substring of an engine voice name to force a specific installed voice. */
    val preferredVoiceName: String? = null,
    val speechRate: Float = 0.95f,
    val pitch: Float = 0.92f,
    /** Spoken phrases that end hands-free conversation mode (matched case-insensitively as whole phrases). */
    val endConversationPhrases: List<String> = listOf(
        "stop", "stop listening", "goodbye", "bye", "bye jarvis", "that's all", "thats all", "thank you that's all", "bas", "band karo"
    ),
    /** Consecutive turns without recognised speech before conversation mode ends. */
    val maxSilentTurns: Int = 2,
    /** Pause after JARVIS finishes speaking before it listens again, so it does not hear its own voice. */
    val relistenDelayMillis: Long = 350,
    val conversationGreeting: String = "I'm listening.",
    val conversationFarewell: String = "Very well. I'll be here if you need me."
) {
    init {
        require(speechRate in 0.5f..2.0f) { "speechRate must be between 0.5 and 2.0" }
        require(pitch in 0.5f..2.0f) { "pitch must be between 0.5 and 2.0" }
        require(maxSilentTurns >= 1) { "maxSilentTurns must be at least 1" }
        require(relistenDelayMillis in 0..5_000) { "relistenDelayMillis must be between 0 and 5000" }
    }

    fun isEndPhrase(transcript: String): Boolean {
        val normalized = transcript.lowercase(Locale.ROOT).replace(PUNCTUATION, "").trim()
        return endConversationPhrases.any { it.lowercase(Locale.ROOT) == normalized }
    }

    /**
     * Chooses the best installed offline voice: preferred name, then preferred locale order,
     * then engine-reported quality (higher first) and latency (lower first).
     */
    fun selectVoice(voices: Collection<Voice>, deviceLocale: Locale): Voice? {
        val usable = voices.filter { voice ->
            !voice.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
        }
        preferredVoiceName?.takeIf { it.isNotBlank() }?.let { wanted ->
            usable.firstOrNull { it.name.contains(wanted, ignoreCase = true) }?.let { return it }
        }
        val localeOrder: List<Locale> = buildList {
            if (deviceLocale.language == "en") preferredVoiceLocales.forEach { add(Locale.forLanguageTag(it)) }
            add(deviceLocale)
        }
        fun localeRank(voice: Voice): Int {
            val exact = localeOrder.indexOfFirst { it == voice.locale }
            if (exact >= 0) return exact
            return if (voice.locale.language == deviceLocale.language) localeOrder.size else Int.MAX_VALUE
        }
        return usable
            .filter { localeRank(it) != Int.MAX_VALUE }
            .sortedWith(compareBy<Voice>({ localeRank(it) }, { -it.quality }, { it.latency }, { it.name }))
            .firstOrNull()
    }

    private companion object {
        val PUNCTUATION = Regex("[\\p{Punct}]")
    }
}
