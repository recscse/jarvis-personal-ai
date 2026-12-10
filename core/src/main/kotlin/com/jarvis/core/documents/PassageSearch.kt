package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId

/** A searchable passage plus the original source location needed to cite it. */
data class PassageSearchCandidate(
    val passageId: String,
    val sourceId: SourceId,
    val sourceDisplayName: String,
    val locator: SourceLocator,
    val ordinal: Int,
    val text: String
)

interface PassageSearchRepository {
    /** Returns FTS candidates for an already-sanitized SQLite FTS query. */
    suspend fun searchCandidates(ftsQuery: String, limit: Int): List<PassageSearchCandidate>
}

data class RetrievedPassage(
    val passageId: String,
    val sourceId: SourceId,
    val sourceDisplayName: String,
    val locator: SourceLocator,
    val ordinal: Int,
    val text: String,
    val score: Double,
    val matchedTerms: List<String>
)

data class PassageSearchResult(
    val query: String,
    val queryTerms: List<String>,
    val passages: List<RetrievedPassage>
)

/**
 * Local, deterministic retrieval over the FTS index. SQLite narrows the candidate set; this
 * class applies stable lexical ranking and preserves source provenance. It never generates facts.
 */
class PassageSearchService(private val repository: PassageSearchRepository) {
    suspend fun search(query: String, limit: Int = DEFAULT_RESULT_LIMIT): PassageSearchResult {
        val terms = tokenize(query).distinct()
        if (terms.isEmpty()) return PassageSearchResult(query, emptyList(), emptyList())

        val safeLimit = limit.coerceIn(1, MAX_RESULT_LIMIT)
        val ftsQuery = terms.joinToString(" OR ") { "\"$it\"" }
        val candidates = repository.searchCandidates(ftsQuery, MAX_CANDIDATES)

        val ranked = candidates.mapNotNull { candidate ->
            val passageTokens = tokenize(candidate.text)
            if (passageTokens.isEmpty()) return@mapNotNull null
            val frequencies = passageTokens.groupingBy { it }.eachCount()
            val matched = terms.filter { frequencies.containsKey(it) }
            if (matched.isEmpty()) return@mapNotNull null

            val coverage = matched.size.toDouble() / terms.size
            val frequencyScore = matched.sumOf { term ->
                kotlin.math.ln(1.0 + (frequencies[term] ?: 0).toDouble())
            } / kotlin.math.sqrt(passageTokens.size.toDouble())
            val containsExactPhrase = passageTokens.size >= terms.size &&
                passageTokens.windowed(terms.size).any { it == terms }
            val phraseBonus = if (containsExactPhrase) 5.0 else 0.0
            val score = coverage * 10.0 + frequencyScore * 3.0 + phraseBonus

            RetrievedPassage(
                passageId = candidate.passageId,
                sourceId = candidate.sourceId,
                sourceDisplayName = candidate.sourceDisplayName,
                locator = candidate.locator,
                ordinal = candidate.ordinal,
                text = candidate.text,
                score = score,
                matchedTerms = matched
            )
        }.sortedWith(
            compareByDescending<RetrievedPassage> { it.score }
                .thenBy { it.sourceDisplayName.lowercase() }
                .thenBy { it.ordinal }
        ).distinctBy { it.passageId }.take(safeLimit)

        return PassageSearchResult(query, terms, ranked)
    }

    private fun tokenize(value: String): List<String> = TOKEN_REGEX.findAll(value.lowercase())
        .map { it.value }
        .toList()

    companion object {
        const val DEFAULT_RESULT_LIMIT = 10
        const val MAX_RESULT_LIMIT = 50
        const val MAX_CANDIDATES = 500
        private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")
    }
}
