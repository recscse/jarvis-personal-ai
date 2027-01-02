package com.jarvis.core.voice

/**
 * The Kokoro voices JARVIS offers and the rules for picking one per sentence. Platform independent so it is unit tested.
 *
 * Speaker ids are those of the `kokoro-int8-multi-lang-v1_0` model (read from the model's own metadata):
 * bm_george=26, bm_lewis=27, bm_daniel=24, am_adam=11, am_michael=16, bf_emma=21, af_heart=3, hf_alpha=31,
 * hm_omega=33, hm_psi=34.
 *
 * None of these is a real person's voice, so D-003 (no imitation of film actors) is respected.
 */
object NeuralVoiceCatalog {
    const val NAME_PREFIX = "kokoro:"
    const val DEFAULT_ID = "bm_george"

    enum class Gender { MALE, FEMALE }

    /** A voice the owner can pick. [hindiId] is the Hindi voice of the same gender used for Devanagari text. */
    data class Voice(
        val id: String,
        val sid: Int,
        val label: String,
        val localeTag: String,
        val gender: Gender,
        val espeakLang: String
    ) {
        /** The name stored in preferences and shown to the controller, e.g. `kokoro:bm_george`. */
        val prefName: String get() = NAME_PREFIX + id
    }

    val ENGLISH: List<Voice> = listOf(
        Voice("bm_george", 26, "George, calm British male", "en-GB", Gender.MALE, "en-gb"),
        Voice("bm_lewis", 27, "Lewis, warm British male", "en-GB", Gender.MALE, "en-gb"),
        Voice("bm_daniel", 24, "Daniel, clear British male", "en-GB", Gender.MALE, "en-gb"),
        Voice("am_adam", 11, "Adam, American male", "en-US", Gender.MALE, "en-us"),
        Voice("am_michael", 16, "Michael, American male", "en-US", Gender.MALE, "en-us"),
        Voice("bf_emma", 21, "Emma, British female", "en-GB", Gender.FEMALE, "en-gb"),
        Voice("af_heart", 3, "Heart, American female", "en-US", Gender.FEMALE, "en-us")
    )

    val HINDI_MALE = Voice("hm_omega", 33, "Omega, Hindi male", "hi-IN", Gender.MALE, "hi")
    val HINDI_FEMALE = Voice("hf_alpha", 31, "Alpha, Hindi female", "hi-IN", Gender.FEMALE, "hi")

    fun byPrefName(name: String?): Voice? =
        if (name == null || !name.startsWith(NAME_PREFIX)) null
        else ENGLISH.firstOrNull { it.id == name.removePrefix(NAME_PREFIX) }

    val default: Voice get() = ENGLISH.first { it.id == DEFAULT_ID }

    /** True when the text contains Devanagari, so it is spoken with the Hindi voice. */
    fun isHindi(text: String): Boolean = text.any { it in '\u0900'..'\u097F' }

    /** The voice (and phonemizer language) for one sentence, given the owner's chosen English voice. */
    fun voiceFor(text: String, chosen: Voice): Voice =
        if (isHindi(text)) (if (chosen.gender == Gender.MALE) HINDI_MALE else HINDI_FEMALE) else chosen
}
