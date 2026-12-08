package com.jarvis.core

import com.jarvis.core.domain.*
import com.jarvis.core.orchestration.CitationVerifier
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CitationVerifierTest {
    private val verifier = CitationVerifier()

    @Test fun rejectsClaimWithoutEvidence() {
        val report = verifier.verify(listOf(Claim("Unsupported claim", emptySet())), emptyMap())
        assertFalse(report.verified)
        assertTrue(report.unsupportedClaims.isNotEmpty())
    }

    @Test fun rejectsUnknownEvidenceId() {
        val id = EvidenceId("missing")
        val report = verifier.verify(listOf(Claim("Claim", setOf(id))), emptyMap())
        assertFalse(report.verified)
        assertTrue(id in report.unknownEvidenceIds)
    }

    @Test fun acceptsStructurallyGroundedClaim() {
        val sourceId = SourceId("doc-1")
        val evidence = EvidenceReference(EvidenceId("e-1"), sourceId, "page:2", "hash")
        val report = verifier.verify(listOf(Claim("Claim", setOf(evidence.id))), mapOf(evidence.id to evidence))
        assertTrue(report.verified)
    }
}
