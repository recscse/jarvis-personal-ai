package com.jarvis.core.orchestration

import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceId

/** Typed relation emitted by an optional local semantic model. Model output remains untrusted. */
enum class SemanticEvidenceRelation { SUPPORTS, CONTRADICTS, NEUTRAL, UNKNOWN }

data class SemanticEvidenceJudgement(
    val relation: SemanticEvidenceRelation,
    /** Raw model score, not a calibrated probability. */
    val score: Double
) {
    init { require(score in 0.0..1.0) }
}

/** Pairwise claim/passage classifier. Implementations must not have tools or execution permissions. */
fun interface SemanticEvidenceJudge {
    fun judge(claim: String, passage: String): SemanticEvidenceJudgement
}

/**
 * Combines deterministic checks with an optional semantic judge.
 *
 * Deterministic contradictions are never overturned. Semantic support is accepted only for a
 * cited passage and only above an explicitly configured score threshold. Uncited support cannot
 * make a claim pass; mixed support and contradiction remains AMBIGUOUS. The threshold must be
 * calibrated on held-out, human-reviewed data before production use.
 */
class HybridClaimEvidenceEvaluator(
    private val semanticJudge: SemanticEvidenceJudge,
    private val minimumAcceptedScore: Double,
    private val deterministic: ClaimEvidenceEvaluator = RuleBasedClaimEvidenceEvaluator()
) : ClaimEvidenceEvaluator {
    init { require(minimumAcceptedScore in 0.0..1.0) }

    override fun evaluate(
        claims: List<Claim>,
        evidenceText: Map<EvidenceId, String>
    ): ClaimEvidenceReport {
        val baseline = deterministic.evaluate(claims, evidenceText)
        val assessments = baseline.assessments.mapIndexed { index, assessment ->
            val claim = claims[index]
            if (assessment.verdict == EvidenceVerdict.CONTRADICTED) return@mapIndexed assessment

            val semanticSupport = linkedSetOf<EvidenceId>()
            val semanticContradiction = linkedSetOf<EvidenceId>()
            evidenceText.forEach { (id, passage) ->
                val judgement = semanticJudge.judge(claim.text, passage)
                if (judgement.score < minimumAcceptedScore) return@forEach
                when (judgement.relation) {
                    SemanticEvidenceRelation.SUPPORTS -> semanticSupport += id
                    SemanticEvidenceRelation.CONTRADICTS -> semanticContradiction += id
                    SemanticEvidenceRelation.NEUTRAL, SemanticEvidenceRelation.UNKNOWN -> Unit
                }
            }

            val supporting = assessment.supportingEvidenceIds + semanticSupport
            val contradicting = assessment.contradictingEvidenceIds + semanticContradiction
            val citedSupporting = supporting intersect claim.evidenceIds
            val uncitedSupporting = supporting - claim.evidenceIds
            val verdict = when {
                assessment.verdict == EvidenceVerdict.AMBIGUOUS -> EvidenceVerdict.AMBIGUOUS
                citedSupporting.isNotEmpty() && contradicting.isNotEmpty() -> EvidenceVerdict.AMBIGUOUS
                contradicting.isNotEmpty() && citedSupporting.isEmpty() -> EvidenceVerdict.CONTRADICTED
                citedSupporting.isNotEmpty() -> EvidenceVerdict.SUPPORTED
                else -> assessment.verdict
            }
            val reasons = assessment.reasons.toMutableList()
            if (semanticSupport.isNotEmpty()) reasons += "Optional semantic judge found supporting passages above the configured score threshold"
            if (semanticContradiction.isNotEmpty()) reasons += "Optional semantic judge found contradictory passages above the configured score threshold"
            if (citedSupporting.isEmpty() && uncitedSupporting.isNotEmpty()) {
                reasons += "Semantic support exists only in an uncited passage"
            }
            assessment.copy(
                verdict = verdict,
                supportingEvidenceIds = citedSupporting,
                contradictingEvidenceIds = contradicting,
                uncitedSupportingEvidenceIds = uncitedSupporting,
                reasons = reasons.distinct()
            )
        }
        return ClaimEvidenceReport(assessments)
    }
}
