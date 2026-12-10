package com.jarvis.core.model

import com.jarvis.core.domain.EvidenceId

/** Minimal, provider-independent context supplied to an answer model. Source text is untrusted data. */
data class ModelEvidenceContext(
    val evidenceId: EvidenceId,
    val sourceDisplayName: String,
    val sourceLocation: String,
    val passageText: String
)

data class ModelAnswerRequest(
    val question: String,
    val evidence: List<ModelEvidenceContext>,
    val maxClaims: Int
) {
    init {
        require(question.isNotBlank())
        require(question.length <= MAX_QUESTION_CHARACTERS)
        require(evidence.size <= MAX_EVIDENCE_ITEMS)
        require(maxClaims in 1..MAX_CLAIMS)
    }

    companion object {
        const val MAX_QUESTION_CHARACTERS = 2_000
        const val MAX_EVIDENCE_ITEMS = 50
        const val MAX_CLAIMS = 20
    }
}

data class ModelAnswerClaim(
    val text: String,
    val evidenceIds: Set<EvidenceId>
)

data class ModelAnswerDraft(val claims: List<ModelAnswerClaim>)

/** Implementations may call a local or remote model, but may only return structured claims. */
interface ModelGateway {
    suspend fun generateAnswer(request: ModelAnswerRequest): ModelAnswerDraft
}

/**
 * Test/development adapter only. Produces exact source excerpts and never pretends to synthesize
 * or understand them. Production UI must not present this as an intelligent model response.
 */
class DeterministicExtractiveModelGateway : ModelGateway {
    override suspend fun generateAnswer(request: ModelAnswerRequest): ModelAnswerDraft =
        ModelAnswerDraft(
            claims = request.evidence.take(request.maxClaims).map { evidence ->
                ModelAnswerClaim(
                    text = evidence.passageText,
                    evidenceIds = setOf(evidence.evidenceId)
                )
            }
        )
}
