package com.jarvis.core.model

import com.jarvis.core.documents.PassageEvidenceLookupService
import com.jarvis.core.documents.VerifiedPassageEvidence
import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceId
import com.jarvis.core.domain.EvidenceReference
import com.jarvis.core.orchestration.CitationVerifier
import com.jarvis.core.orchestration.ClaimEvidenceEvaluator
import com.jarvis.core.orchestration.ClaimEvidenceReport
import com.jarvis.core.orchestration.EvidenceVerdict
import com.jarvis.core.orchestration.RuleBasedClaimEvidenceEvaluator
import com.jarvis.core.orchestration.ClaimSupportReport
import com.jarvis.core.orchestration.LexicalClaimSupportVerifier

/** Structural citation status only; this does not prove that a passage semantically entails a claim. */
enum class AnswerGenerationStatus {
    NO_EVIDENCE,
    EVIDENCE_INCOMPLETE,
    MODEL_OUTPUT_REJECTED,
    CITATIONS_REJECTED,
    CLAIM_SUPPORT_REJECTED,
    EVIDENCE_VERIFICATION_REJECTED,
    EVIDENCE_VERIFICATION_VALIDATED
}

data class AnswerGenerationResult(
    val status: AnswerGenerationStatus,
    val claims: List<Claim> = emptyList(),
    val evidence: Map<EvidenceId, EvidenceReference> = emptyMap(),
    val missingEvidenceIds: List<String> = emptyList(),
    val invalidEvidenceIds: List<String> = emptyList(),
    val rejectionReason: String? = null,
    val claimSupportReport: ClaimSupportReport? = null,
    val claimEvidenceReport: ClaimEvidenceReport? = null
) {
    val citationsStructurallyValid: Boolean get() = status in setOf(
        AnswerGenerationStatus.CLAIM_SUPPORT_REJECTED,
        AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED,
        AnswerGenerationStatus.EVIDENCE_VERIFICATION_VALIDATED
    )
    val claimsLexicallySupported: Boolean get() = status in setOf(
        AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED,
        AnswerGenerationStatus.EVIDENCE_VERIFICATION_VALIDATED
    )
    val claimsEvidenceValidated: Boolean get() = status == AnswerGenerationStatus.EVIDENCE_VERIFICATION_VALIDATED
}

/** Coordinates persisted evidence lookup, a provider-independent model gateway and citation checks. */
class AnswerGenerationService(
    private val evidenceLookup: PassageEvidenceLookupService,
    private val modelGateway: ModelGateway,
    private val citationVerifier: CitationVerifier = CitationVerifier(),
    private val claimSupportVerifier: LexicalClaimSupportVerifier = LexicalClaimSupportVerifier(),
    private val claimEvidenceEvaluator: ClaimEvidenceEvaluator = RuleBasedClaimEvidenceEvaluator()
) {
    suspend fun answer(
        question: String,
        evidenceIds: List<String>,
        maxClaims: Int = DEFAULT_MAX_CLAIMS
    ): AnswerGenerationResult {
        require(question.isNotBlank()) { "Question cannot be blank" }
        require(question.length <= ModelAnswerRequest.MAX_QUESTION_CHARACTERS) { "Question is too long" }
        require(maxClaims in 1..ModelAnswerRequest.MAX_CLAIMS) { "Invalid maximum claim count" }
        if (evidenceIds.isEmpty()) return AnswerGenerationResult(AnswerGenerationStatus.NO_EVIDENCE)

        val lookup = evidenceLookup.lookup(evidenceIds)
        if (!lookup.complete || lookup.verified.isEmpty()) {
            return AnswerGenerationResult(
                status = AnswerGenerationStatus.EVIDENCE_INCOMPLETE,
                missingEvidenceIds = lookup.missingIds,
                invalidEvidenceIds = lookup.invalidIds
            )
        }

        val contexts = lookup.verified.map { it.toModelContext() }
        val draft = modelGateway.generateAnswer(
            ModelAnswerRequest(question = question, evidence = contexts, maxClaims = maxClaims)
        )
        val validationError = validateDraft(draft, maxClaims)
        if (validationError != null) {
            return AnswerGenerationResult(
                status = AnswerGenerationStatus.MODEL_OUTPUT_REJECTED,
                rejectionReason = validationError
            )
        }

        val claims = draft.claims.map { Claim(it.text, it.evidenceIds) }
        val evidence = lookup.verified.associate {
            val reference = it.toEvidenceReference()
            reference.id to reference
        }
        val report = citationVerifier.verify(claims, evidence)
        if (!report.verified) {
            return AnswerGenerationResult(
                status = AnswerGenerationStatus.CITATIONS_REJECTED,
                claims = claims,
                evidence = evidence,
                rejectionReason = buildString {
                    if (report.unsupportedClaims.isNotEmpty()) append("One or more claims have no evidence IDs. ")
                    if (report.unknownEvidenceIds.isNotEmpty()) append("One or more claims reference unknown evidence IDs.")
                }.trim()
            )
        }

        val evidenceText = lookup.verified.associate { EvidenceId(it.evidenceId) to it.text }
        val supportReport = claimSupportVerifier.verify(claims, evidenceText)
        if (!supportReport.supported) {
            return AnswerGenerationResult(
                status = AnswerGenerationStatus.CLAIM_SUPPORT_REJECTED,
                claims = claims,
                evidence = evidence,
                rejectionReason = supportReport.assessments.filterNot { it.supported }
                    .joinToString("; ") { it.reason },
                claimSupportReport = supportReport
            )
        }

        val evidenceReport = claimEvidenceEvaluator.evaluate(claims, evidenceText)
        if (!evidenceReport.allSupported) {
            return AnswerGenerationResult(
                status = AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED,
                claims = claims,
                evidence = evidence,
                rejectionReason = evidenceReport.assessments
                    .filter { it.verdict != EvidenceVerdict.SUPPORTED }
                    .joinToString("; ") { assessment ->
                        "${assessment.verdict}: ${assessment.reasons.joinToString(", ")}"
                    },
                claimSupportReport = supportReport,
                claimEvidenceReport = evidenceReport
            )
        }

        return AnswerGenerationResult(
            status = AnswerGenerationStatus.EVIDENCE_VERIFICATION_VALIDATED,
            claims = claims,
            evidence = evidence,
            claimSupportReport = supportReport,
            claimEvidenceReport = evidenceReport
        )
    }

    private fun validateDraft(draft: ModelAnswerDraft, maxClaims: Int): String? {
        if (draft.claims.isEmpty()) return "The model returned no answer claims"
        if (draft.claims.size > maxClaims) return "The model exceeded the requested claim limit"
        if (draft.claims.any { it.text.isBlank() }) return "The model returned a blank claim"
        if (draft.claims.any { it.text.length > MAX_CLAIM_CHARACTERS }) return "A model claim exceeded the character limit"
        if (draft.claims.any { it.evidenceIds.size > MAX_EVIDENCE_PER_CLAIM }) return "A claim cited too many evidence items"
        return null
    }

    private fun VerifiedPassageEvidence.toModelContext() = ModelEvidenceContext(
        evidenceId = EvidenceId(evidenceId),
        sourceDisplayName = sourceDisplayName,
        sourceLocation = buildString {
            append("block=").append(locator.blockIndex)
            locator.pageNumber?.let { append("; page=").append(it) }
            if (locator.headingPath.isNotEmpty()) append("; heading=").append(locator.headingPath.joinToString(" / "))
        },
        passageText = text
    )

    private fun VerifiedPassageEvidence.toEvidenceReference() = EvidenceReference(
        id = EvidenceId(evidenceId),
        sourceId = sourceId,
        locator = buildString {
            append("block=").append(locator.blockIndex)
            locator.pageNumber?.let { append("; page=").append(it) }
            if (locator.headingPath.isNotEmpty()) append("; heading=").append(locator.headingPath.joinToString(" / "))
        },
        excerptHash = passageTextSha256
    )

    companion object {
        const val DEFAULT_MAX_CLAIMS = 8
        const val MAX_CLAIM_CHARACTERS = 2_000
        const val MAX_EVIDENCE_PER_CLAIM = 10
    }
}
