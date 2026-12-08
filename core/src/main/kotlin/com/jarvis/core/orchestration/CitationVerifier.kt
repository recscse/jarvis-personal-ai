package com.jarvis.core.orchestration

import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceReference
import com.jarvis.core.domain.VerificationReport

/** Deterministic structural verifier. Semantic entailment requires a separate evaluator. */
class CitationVerifier {
    fun verify(
        claims: List<Claim>,
        availableEvidence: Map<com.jarvis.core.domain.EvidenceId, EvidenceReference>
    ): VerificationReport {
        val unsupported = claims.filter { it.evidenceIds.isEmpty() }.map { it.text }
        val unknown = claims.flatMap { it.evidenceIds }.toSet() - availableEvidence.keys
        return VerificationReport(
            verified = unsupported.isEmpty() && unknown.isEmpty(),
            unsupportedClaims = unsupported,
            unknownEvidenceIds = unknown
        )
    }
}
