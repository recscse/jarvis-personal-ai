package com.jarvis.core.orchestration

/**
 * Conservative token normalization for common English paraphrases and a small Hindi/Hinglish
 * vocabulary. This is a deterministic lexical aid, not translation or general semantic inference.
 */
internal object EvidenceTextNormalizer {
    private val aliases = mapOf(
        // Product and source nouns.
        "application" to "app", "software" to "app", "program" to "app", "ऐप" to "app",
        "file" to "document", "files" to "document", "documents" to "document", "docs" to "document",
        "फाइल" to "document", "फ़ाइल" to "document", "दस्तावेज" to "document", "दस्तावेज़" to "document",
        "phone" to "device", "mobile" to "device", "handset" to "device", "फोन" to "device", "मोबाइल" to "device", "डिवाइस" to "device",
        // Storage / location verbs.
        "saves" to "store", "save" to "store", "saved" to "store", "saving" to "store",
        "keeps" to "store", "keep" to "store", "kept" to "store", "retains" to "store", "retain" to "store",
        "stores" to "store", "stored" to "store", "सहेजता" to "store", "सहेजती" to "store", "रखता" to "store", "रखती" to "store", "रखते" to "store", "संग्रहित" to "store",
        "ondevice" to "local", "locally" to "local", "स्थानीय" to "local", "लोकल" to "local",
        // Common capability paraphrases.
        "works" to "operate", "work" to "operate", "working" to "operate", "runs" to "operate", "run" to "operate", "operates" to "operate",
        "ऑफलाइन" to "offline", "ऑनलाइन" to "online",
        "कार्य" to "operate", "चलता" to "operate", "चलती" to "operate", "काम" to "operate",
        "supports" to "support", "supported" to "support", "सहायता" to "support",
        "begins" to "start", "began" to "start", "commences" to "start",
        "ends" to "stop", "ended" to "stop", "terminates" to "stop",
        // Negation is canonicalized separately too, so Hindi/Hinglish cannot silently look positive.
        "nahi" to "no", "nahin" to "no", "नहीं" to "no", "नही" to "no"
    )

    private val stopWords = setOf(
        "a", "an", "the", "and", "or", "but", "if", "then", "than", "to", "of", "in", "on", "at",
        "by", "for", "from", "with", "as", "is", "are", "was", "were", "be", "been", "being",
        "it", "its", "this", "that", "these", "those", "there", "here", "what", "which", "who",
        "whom", "whose", "when", "where", "why", "how", "do", "does", "did", "can", "could",
        "would", "should", "will", "shall", "may", "might", "must", "hai", "hain", "tha", "thi",
        "the", "ka", "ke", "ki", "ko", "se", "par", "mein", "me", "ye", "yah", "aur", "ek", "abhi", "aaj", "karta", "karti", "karte", "karata", "karati",
        "का", "के", "की", "को", "से", "पर", "में", "है", "हैं", "था", "थी", "थे", "और", "एक", "अभी", "आज", "करता", "करती", "करते", "देता", "देती"
    )

    fun terms(text: String): Set<String> = TOKEN_REGEX.findAll(text.lowercase())
        .map { aliases[it.value] ?: it.value }
        .filterNot { it in stopWords }
        .toSet()

    fun hasNegation(text: String): Boolean = NEGATION_REGEX.containsMatchIn(text.lowercase())

    fun hasCertainty(text: String): Boolean = CERTAINTY_REGEX.containsMatchIn(text.lowercase())
    fun hasHedging(text: String): Boolean = HEDGING_REGEX.containsMatchIn(text.lowercase())
    fun hasCurrentScope(text: String): Boolean = CURRENT_SCOPE_REGEX.containsMatchIn(text.lowercase())
    fun hasPastScope(text: String): Boolean = PAST_SCOPE_REGEX.containsMatchIn(text.lowercase())

    /** Returns a named entity mismatch only when both sides contain explicit, distinct names. */
    fun hasConflictingNamedEntities(claim: String, evidence: String): Boolean {
        val claimEntities = namedEntities(claim)
        val evidenceEntities = namedEntities(evidence)
        return claimEntities.isNotEmpty() && evidenceEntities.isNotEmpty() &&
            claimEntities.intersect(evidenceEntities).isEmpty()
    }

    /** Detects simple subject-predicate-object comparison reversals, not arbitrary comparisons. */
    fun hasComparisonConflict(claim: String, evidence: String): Boolean {
        val left = comparison(claim) ?: return false
        val right = comparison(evidence) ?: return false
        val sameDirection = left.direction == right.direction &&
            left.subject.equals(right.subject, ignoreCase = true) &&
            left.objectName.equals(right.objectName, ignoreCase = true)
        val reversedSamePredicate = left.direction == right.direction &&
            left.subject.equals(right.objectName, ignoreCase = true) &&
            left.objectName.equals(right.subject, ignoreCase = true)
        val oppositeSamePair = left.direction != right.direction &&
            left.subject.equals(right.subject, ignoreCase = true) &&
            left.objectName.equals(right.objectName, ignoreCase = true)
        return !sameDirection && (reversedSamePredicate || oppositeSamePair)
    }

    private data class Comparison(val subject: String, val direction: Int, val objectName: String)

    private fun comparison(text: String): Comparison? {
        val match = COMPARISON_REGEX.find(text) ?: return null
        val relation = match.groupValues[2].lowercase()
        val direction = when (relation) {
            "faster than", "higher than", "greater than", "more than", "stronger than", "older than", "expensive than" -> 1
            "slower than", "lower than", "less than", "weaker than", "younger than", "cheaper than" -> -1
            else -> return null
        }
        return Comparison(match.groupValues[1], direction, match.groupValues[3])
    }

    private fun namedEntities(text: String): Set<String> {
        val tokens = ENTITY_REGEX.findAll(text).map { it.value }.toList()
        return tokens.filterNot { it.lowercase() in COMMON_CAPITALIZED_WORDS }.toSet()
    }

    private val TOKEN_REGEX = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private val ENTITY_REGEX = Regex("(?<![\\p{L}])(?:[A-Z][a-zA-Z0-9_-]*|[A-Z]{2,})(?![\\p{L}])")
    private val COMPARISON_REGEX = Regex(
        "\\b([A-Z][A-Za-z0-9_-]*)\\s+(?:is\\s+)?(faster than|slower than|higher than|lower than|greater than|less than|more than|less than|stronger than|weaker than|older than|younger than|expensive than|cheaper than)\\s+([A-Z][A-Za-z0-9_-]*)\\b"
    )
    private val COMMON_CAPITALIZED_WORDS = setOf("the", "this", "that", "these", "those", "a", "an", "in", "on", "for", "from", "with", "as", "it", "jarvis")
    private val NEGATION_REGEX = Regex("\\b(not|never|no|cannot|can't|doesn't|don't|didn't|isn't|aren't|wasn't|weren't|without|neither|nor|nahi|nahin)\\b|नहीं|नही")
    private val CERTAINTY_REGEX = Regex("\\b(always|never|all|every|only|must|certainly|definitely|proves|guarantees|guaranteed|hamesha)\\b|हमेशा|निश्चित")
    private val HEDGING_REGEX = Regex("\\b(may|might|could|possibly|perhaps|likely|unlikely|suggests|appears|seems|can)\\b|शायद|संभवतः|हो सकता")
    private val CURRENT_SCOPE_REGEX = Regex("\\b(currently|now|today|at present|presently|abhi|aaj)\\b|वर्तमान|अभी|आज")
    private val PAST_SCOPE_REGEX = Regex("\\b(previously|formerly|historically|in the past|used to|pehle|pahle|as of 19\\d{2}|as of 20\\d{2})\\b|पहले|पूर्व में")
}
