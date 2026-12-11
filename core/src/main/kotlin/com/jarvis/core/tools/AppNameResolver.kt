package com.jarvis.core.tools

import java.util.Locale

/** A launchable app as the device reports it. [id] is opaque to core (the Android package name). */
data class InstalledApp(val label: String, val id: String)

sealed interface AppResolution {
    data class Match(val app: InstalledApp) : AppResolution
    /** Several apps fit equally well; ask the user. At most three options, best first. */
    data class Ambiguous(val options: List<InstalledApp>) : AppResolution
    data object NotFound : AppResolution
}

/**
 * Resolves a spoken app name to one installed app, deterministically:
 * exact name → unique prefix → unique containment → small spelling distance. Common Devanagari and nickname
 * spellings are mapped by [aliases] (configuration, D-005). Never picks arbitrarily between equally good matches.
 */
class AppNameResolver(private val aliases: Map<String, String> = DEFAULT_ALIASES) {
    private val normalizedAliases = aliases.entries.associate { (spoken, canonical) -> key(spoken) to key(canonical) }

    fun resolve(spoken: String, apps: List<InstalledApp>): AppResolution {
        val raw = key(spoken.trim().lowercase(Locale.ROOT).removeSuffix(" app").removeSuffix(" ऐप"))
        if (raw.isEmpty() || apps.isEmpty()) return AppResolution.NotFound
        val wanted = normalizedAliases[raw] ?: raw
        val keyed = apps.map { it to key(it.label) }.filter { it.second.isNotEmpty() }

        pick(keyed.filter { it.second == wanted })?.let { return it }
        if (wanted.length >= 3) {
            pick(keyed.filter { it.second.startsWith(wanted) })?.let { return it }
            pick(keyed.filter { it.second.contains(wanted) })?.let { return it }
        }
        if (wanted.length >= 4) {
            val limit = if (wanted.length >= 7) 2 else 1
            val scored = keyed.map { it to distance(wanted, it.second) }.filter { it.second <= limit }
            val best = scored.minOfOrNull { it.second }
            if (best != null) pick(scored.filter { it.second == best }.map { it.first })?.let { return it }
        }
        return AppResolution.NotFound
    }

    private fun pick(candidates: List<Pair<InstalledApp, String>>): AppResolution? = when {
        candidates.isEmpty() -> null
        candidates.size == 1 -> AppResolution.Match(candidates.single().first)
        else -> AppResolution.Ambiguous(
            candidates.sortedWith(compareBy({ it.second.length }, { it.first.label })).take(3).map { it.first }
        )
    }

    private fun key(text: String): String = text.lowercase(Locale.ROOT).replace(NON_NAME, "")

    /** Levenshtein distance, bounded inputs (app names). */
    private fun distance(a: String, b: String): Int {
        if (kotlin.math.abs(a.length - b.length) > 2) return Int.MAX_VALUE
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }

    companion object {
        private val NON_NAME = Regex("[^\\p{L}\\p{M}\\p{N}]")

        /** Spoken form → app label. Extend for apps the owner uses; keys and values are matched without spaces/case. */
        val DEFAULT_ALIASES: Map<String, String> = mapOf(
            "व्हाट्सएप" to "whatsapp", "वॉट्सऐप" to "whatsapp", "whatsup" to "whatsapp", "whats app" to "whatsapp",
            "यूट्यूब" to "youtube", "you tube" to "youtube", "yt" to "youtube",
            "इंस्टाग्राम" to "instagram", "insta" to "instagram",
            "फेसबुक" to "facebook", "fb" to "facebook",
            "कैमरा" to "camera", "कैलकुलेटर" to "calculator", "गैलरी" to "gallery", "फोटोज" to "photos",
            "सेटिंग्स" to "settings", "सेटिंग" to "settings", "setting" to "settings",
            "घड़ी" to "clock", "घडी" to "clock", "कैलेंडर" to "calendar", "मैप्स" to "maps", "मैप" to "maps",
            "जीमेल" to "gmail", "क्रोम" to "chrome", "फोन" to "phone", "मैसेज" to "messages", "messages app" to "messages",
            "gpay" to "google pay", "जीपे" to "google pay", "phonepay" to "phonepe", "फोनपे" to "phonepe",
            "पेटीएम" to "paytm", "spotify app" to "spotify", "स्पॉटिफाई" to "spotify"
        )
    }
}
