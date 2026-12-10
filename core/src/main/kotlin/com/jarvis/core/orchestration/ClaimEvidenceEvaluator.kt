package com.jarvis.core.orchestration

import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceId

/** Deterministic evidence verdict. These rules are guardrails, not a semantic entailment model. */
enum class EvidenceVerdict { SUPPORTED, CONTRADICTED, INSUFFICIENT, AMBIGUOUS }

data class ClaimEvidenceAssessment(
    val claimText: String,
    val verdict: EvidenceVerdict,
    val supportingEvidenceIds: Set<EvidenceId>,
    val contradictingEvidenceIds: Set<EvidenceId>,
    val uncitedSupportingEvidenceIds: Set<EvidenceId>,
    val reasons: List<String>
)

data class ClaimEvidenceReport(val assessments: List<ClaimEvidenceAssessment>) {
    val allSupported: Boolean get() = assessments.isNotEmpty() && assessments.all { it.verdict == EvidenceVerdict.SUPPORTED }
}

/**
 * Evaluates claims against all retrieved passages, requires the supporting passage to be cited, and
 * detects relevant contradictions even when the model omits those passages from its citations.
 * It deliberately prefers INSUFFICIENT or AMBIGUOUS over guessing when wording, certainty or
 * time scope cannot be reconciled.
 *
 * Deterministic rules cover lexical relevance, a bounded English/Hindi/Hinglish alias vocabulary,
 * explicit negation, selected opposite predicates, numeric conflicts, certainty inflation,
 * simple named-entity mismatch, selected pairwise comparisons and explicit past/current scope.
 * This remains a conservative lexical guardrail, not general semantic entailment or translation.
 */
class RuleBasedClaimEvidenceEvaluator(
    private val minimumSentenceCoverage: Double = DEFAULT_MINIMUM_SENTENCE_COVERAGE
) : ClaimEvidenceEvaluator {
    init { require(minimumSentenceCoverage in 0.0..1.0) }

    override fun evaluate(
        claims: List<Claim>,
        evidenceText: Map<EvidenceId, String>
    ): ClaimEvidenceReport {
        val assessments = claims.map { claim -> evaluateClaim(claim, evidenceText) }
        return ClaimEvidenceReport(assessments)
    }

    private fun evaluateClaim(claim: Claim, evidenceText: Map<EvidenceId, String>): ClaimEvidenceAssessment {
        if (claim.evidenceIds.isEmpty()) {
            return assessment(claim, EvidenceVerdict.INSUFFICIENT, reasons = listOf("Claim has no cited evidence"))
        }

        val cited = claim.evidenceIds.mapNotNull { id -> evidenceText[id]?.let { id to it } }
        if (cited.isEmpty()) {
            return assessment(claim, EvidenceVerdict.INSUFFICIENT, reasons = listOf("No cited evidence is available"))
        }
        // Inspect all retrieved passages, not only those the model chose to cite, so a model
        // cannot hide a relevant contradiction by omitting that passage from its citations.
        val available = evidenceText.entries.map { it.key to it.value }

        val claimTerms = EvidenceTextNormalizer.terms(claim.text)
        if (claimTerms.isEmpty()) {
            return assessment(claim, EvidenceVerdict.INSUFFICIENT, reasons = listOf("Claim has no checkable content terms"))
        }

        val supporting = linkedSetOf<EvidenceId>()
        val contradicting = linkedSetOf<EvidenceId>()
        val reasons = linkedSetOf<String>()

        available.forEach { (id, passage) ->
            val sentences = splitSentences(passage).ifEmpty { listOf(passage) }
            var passageSupports = false
            var passageContradicts = false
            var passageUncertain = false

            sentences.forEach sentenceLoop@{ sentence ->
                if (EvidenceTextNormalizer.hasConflictingNamedEntities(claim.text, sentence)) return@sentenceLoop
                val sentenceTerms = EvidenceTextNormalizer.terms(sentence)
                val shared = claimTerms intersect sentenceTerms
                val coverage = shared.size.toDouble() / claimTerms.size
                val negationConflict = EvidenceTextNormalizer.hasNegation(claim.text) != EvidenceTextNormalizer.hasNegation(sentence)
                val oppositePredicateConflict = hasOppositePredicate(claimTerms, sentenceTerms)
                val comparisonConflict = EvidenceTextNormalizer.hasComparisonConflict(claim.text, sentence)
                val claimNumbers = numbers(claim.text)
                val evidenceNumbers = numbers(sentence)
                val numericConflict = claimNumbers.isNotEmpty() && evidenceNumbers.isNotEmpty() && !evidenceNumbers.containsAll(claimNumbers)
                val contradictionSignal = negationConflict || oppositePredicateConflict || comparisonConflict || numericConflict
                // Contradictions often differ in the predicate or number itself, lowering lexical
                // overlap. Permit a lower overlap floor only when an explicit conflict pattern fires.
                if (coverage < minimumSentenceCoverage && !(coverage >= MINIMUM_CONTRADICTION_COVERAGE && contradictionSignal)) {
                    return@sentenceLoop
                }

                var sentenceContradicts = false
                if (negationConflict) {
                    sentenceContradicts = true
                    reasons += "Explicit negation conflicts with the claim"
                }

                if (oppositePredicateConflict || comparisonConflict) {
                    sentenceContradicts = true
                    reasons += "Evidence contains an explicit opposite predicate or reversed comparison"
                }

                if (numericConflict) {
                    sentenceContradicts = true
                    reasons += "Numeric values conflict with the cited sentence"
                }

                if (sentenceContradicts) passageContradicts = true
                else {
                    var sentenceUncertain = false
                    if (EvidenceTextNormalizer.hasCertainty(claim.text) && EvidenceTextNormalizer.hasHedging(sentence)) {
                        sentenceUncertain = true
                        reasons += "Claim expresses more certainty than the evidence"
                    }
                    if (EvidenceTextNormalizer.hasCurrentScope(claim.text) && EvidenceTextNormalizer.hasPastScope(sentence)) {
                        sentenceUncertain = true
                        reasons += "Current claim is supported only by explicitly historical evidence"
                    }
                    if (sentenceUncertain) passageUncertain = true else passageSupports = true
                }
            }

            if (passageContradicts) contradicting += id
            if (passageSupports) supporting += id
            if (passageUncertain && !passageSupports && !passageContradicts) {
                reasons += "Evidence is relevant but does not establish the claim's scope"
            }
        }

        val citedSupporting = supporting intersect claim.evidenceIds
        val uncitedSupporting = supporting - claim.evidenceIds
        val verdict = when {
            citedSupporting.isNotEmpty() && contradicting.isNotEmpty() -> EvidenceVerdict.AMBIGUOUS
            contradicting.isNotEmpty() -> EvidenceVerdict.CONTRADICTED
            citedSupporting.isNotEmpty() -> EvidenceVerdict.SUPPORTED
            else -> EvidenceVerdict.INSUFFICIENT
        }
        if (citedSupporting.isEmpty() && uncitedSupporting.isNotEmpty()) {
            reasons += "Relevant support exists, but the claim does not cite the supporting passage"
        }
        if (verdict == EvidenceVerdict.INSUFFICIENT && reasons.isEmpty()) {
            reasons += "No cited sentence provides sufficient matching evidence"
        }
        if (verdict == EvidenceVerdict.AMBIGUOUS) {
            reasons += "Retrieved evidence contains both supporting and contradictory signals"
        }
        return assessment(claim, verdict, citedSupporting, contradicting, uncitedSupporting, reasons.toList())
    }

    private fun assessment(
        claim: Claim,
        verdict: EvidenceVerdict,
        supporting: Set<EvidenceId> = emptySet(),
        contradicting: Set<EvidenceId> = emptySet(),
        uncitedSupporting: Set<EvidenceId> = emptySet(),
        reasons: List<String>
    ) = ClaimEvidenceAssessment(claim.text, verdict, supporting, contradicting, uncitedSupporting, reasons.distinct())

    private fun splitSentences(text: String): List<String> =
        text.split(Regex("(?<=[.!?।])\\s+|\\n+")).map(String::trim).filter(String::isNotEmpty)

    private fun numbers(text: String): Set<String> = NUMBER_REGEX.findAll(text)
        .map { it.value.replace(",", "") }
        .toSet()

    private fun hasOppositePredicate(claimTerms: Set<String>, evidenceTerms: Set<String>): Boolean =
        OPPOSITE_GROUPS.any { group ->
            val claimSide = group.indexOfFirst { predicate -> claimTerms.any { it in predicate } }
            val evidenceSide = group.indexOfFirst { predicate -> evidenceTerms.any { it in predicate } }
            claimSide >= 0 && evidenceSide >= 0 && claimSide != evidenceSide
        }

    companion object {
        const val DEFAULT_MINIMUM_SENTENCE_COVERAGE = 0.70
        const val MINIMUM_CONTRADICTION_COVERAGE = 0.40
        private val NUMBER_REGEX = Regex("(?<![\\p{L}])\\d+(?:,\\d{3})*(?:\\.\\d+)?%?(?![\\p{L}])")
        private val OPPOSITE_GROUPS = listOf(
            listOf(setOf("increase", "increases", "increased", "increasing", "rise", "rises", "rose", "higher", "grow", "grows", "grew"),
                setOf("decrease", "decreases", "decreased", "decreasing", "fall", "falls", "fell", "lower", "drop", "drops", "dropped", "reduce", "reduces", "reduced")),
            listOf(setOf("enable", "enables", "enabled", "allow", "allows", "allowed"),
                setOf("disable", "disables", "disabled", "block", "blocks", "blocked", "prevent", "prevents", "prevented")),
            listOf(setOf("include", "includes", "included"), setOf("exclude", "excludes", "excluded")),
            listOf(setOf("pass", "passes", "passed", "succeed", "succeeds", "succeeded"),
                setOf("fail", "fails", "failed", "failure")),
            listOf(setOf("start", "starts", "started", "begin", "begins", "began"),
                setOf("stop", "stops", "stopped", "end", "ends", "ended")),
            listOf(setOf("safe", "safely"), setOf("unsafe", "dangerous")),
            listOf(setOf("present", "exists", "available"), setOf("absent", "missing", "unavailable"))
        )
    }
}

interface ClaimEvidenceEvaluator {
    fun evaluate(claims: List<Claim>, evidenceText: Map<EvidenceId, String>): ClaimEvidenceReport
}
