package com.jarvis.app.voice

import android.content.SharedPreferences
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Voice behaviour as configuration with validated defaults (decision D-005).
 * Defaults aim for a calm, clear assistant voice; they are not tied to any real person's voice (D-003).
 *
 * Rate and pitch default to 1.0: shifting pitch or slowing a synthetic voice adds audible artefacts, which is a large
 * part of why speech sounds robotic. Voice choice is quality-first (see [selectVoice]).
 */
data class VoiceSettings(
    /** Preferred offline voice locales, best first, used as a tie-break when the device language is English. */
    val preferredVoiceLocales: List<String> = listOf("en-GB", "en-IN", "en-US"),
    /** Optional substring of an engine voice name to force a specific installed voice. */
    val preferredVoiceName: String? = null,
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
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

    /** Offline, installed voices in a language JARVIS speaks (device language, plus the preferred English locales). */
    fun usableVoices(voices: Collection<Voice>, deviceLocale: Locale): List<Voice> =
        voices.filter { voice ->
            !voice.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty() &&
                localeRank(voice, deviceLocale) != Int.MAX_VALUE
        }

    /**
     * Chooses the best installed offline voice: the preferred name if set, otherwise engine-reported quality (highest
     * first), then preferred locale order, then latency. Quality leads because a high-quality neural voice in a
     * neighbouring English locale sounds far better than a basic voice in the preferred one.
     */
    fun selectVoice(voices: Collection<Voice>, deviceLocale: Locale): Voice? {
        preferredVoiceName?.takeIf { it.isNotBlank() }?.let { wanted ->
            usableVoices(voices, deviceLocale).firstOrNull { it.name.equals(wanted, ignoreCase = true) }?.let { return it }
            usableVoices(voices, deviceLocale).firstOrNull { it.name.contains(wanted, ignoreCase = true) }?.let { return it }
        }
        return usableVoices(voices, deviceLocale)
            .sortedWith(compareBy<Voice>({ -it.quality }, { localeRank(it, deviceLocale) }, { it.latency }, { it.name }))
            .firstOrNull()
    }

    private fun localeOrder(deviceLocale: Locale): List<Locale> = buildList {
        if (deviceLocale.language == "en") preferredVoiceLocales.forEach { add(Locale.forLanguageTag(it)) }
        add(deviceLocale)
    }

    private fun localeRank(voice: Voice, deviceLocale: Locale): Int {
        val order = localeOrder(deviceLocale)
        val exact = order.indexOfFirst { it == voice.locale }
        if (exact >= 0) return exact
        return if (voice.locale.language == deviceLocale.language) order.size else Int.MAX_VALUE
    }

    private companion object {
        val PUNCTUATION = Regex("[\\p{Punct}]")
    }
}

/** Saves the few voice choices the owner can change in Settings; everything else stays configuration. */
object VoicePreferences {
    private const val KEY_VOICE_NAME = "voice_name"
    private const val KEY_VOICE_RATE = "voice_rate"
    const val MIN_RATE = 0.8f
    const val MAX_RATE = 1.3f

    fun load(prefs: SharedPreferences, base: VoiceSettings = VoiceSettings()): VoiceSettings = base.copy(
        preferredVoiceName = prefs.getString(KEY_VOICE_NAME, null)?.takeIf { it.isNotBlank() },
        speechRate = prefs.getFloat(KEY_VOICE_RATE, base.speechRate).coerceIn(MIN_RATE, MAX_RATE)
    )

    fun saveVoiceName(prefs: SharedPreferences, name: String?) {
        prefs.edit().putString(KEY_VOICE_NAME, name).apply()
    }

    fun saveRate(prefs: SharedPreferences, rate: Float) {
        prefs.edit().putFloat(KEY_VOICE_RATE, rate.coerceIn(MIN_RATE, MAX_RATE)).apply()
    }
}
