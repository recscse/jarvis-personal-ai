package com.jarvis.core.orchestration

import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceId

/** Result of a conservative lexical comparison; it is not a semantic entailment proof. */
data class ClaimSupportAssessment(
    val claimText: String,
    val supported: Boolean,
    val matchedTerms: Set<String>,
    val requiredTerms: Set<String>,
    val coverage: Double,
    val reason: String
)

data class ClaimSupportReport(val supported: Boolean, val assessments: List<ClaimSupportAssessment>)

/**
 * Rejects claims whose key terms/numbers are not present in their cited passages. This catches
 * unrelated citations but cannot establish implication, temporal validity or semantic entailment.
 */
class LexicalClaimSupportVerifier(private val minimumCoverage: Double = DEFAULT_MINIMUM_COVERAGE) {
    init { require(minimumCoverage in 0.0..1.0) }

    fun verify(claims: List<Claim>, evidenceText: Map<EvidenceId, String>): ClaimSupportReport {
        val assessments = claims.map { claim ->
            val claimTerms = EvidenceTextNormalizer.terms(claim.text)
            val citedPassages = claim.evidenceIds.mapNotNull { evidenceText[it] }
            val passageScores = citedPassages.map { passage ->
                val evidenceTerms = EvidenceTextNormalizer.terms(passage)
                val matched = claimTerms intersect evidenceTerms
                val coverage = if (claimTerms.isEmpty()) 0.0 else matched.size.toDouble() / claimTerms.size
                Triple(matched, coverage, evidenceTerms)
            }
            val best = passageScores.maxByOrNull { it.second }
            val matched = best?.first.orEmpty()
            val coverage = best?.second ?: 0.0
            val missingNumbers = claimTerms.filter { it.all(Char::isDigit) && it !in best?.third.orEmpty() }
            val supported = citedPassages.isNotEmpty() && claimTerms.isNotEmpty() &&
                missingNumbers.isEmpty() && coverage >= minimumCoverage
            val reason = when {
                claim.evidenceIds.isEmpty() -> "Claim has no evidence IDs"
                citedPassages.isEmpty() -> "No cited evidence is available"
                claimTerms.isEmpty() -> "Claim contains no checkable content terms"
                missingNumbers.isNotEmpty() -> "Claim contains numeric values absent from its best-matching cited passage"
                coverage < minimumCoverage -> "No individual cited passage has enough claim-term coverage"
                else -> "At least one individual cited passage has sufficient lexical overlap"
            }
            ClaimSupportAssessment(claim.text, supported, matched, claimTerms, coverage, reason)
        }
        return ClaimSupportReport(assessments.all { it.supported }, assessments)
    }

    companion object {
        const val DEFAULT_MINIMUM_COVERAGE = 0.65
    }
}
