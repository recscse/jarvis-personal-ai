package com.jarvis.core

import com.jarvis.core.domain.Claim
import com.jarvis.core.domain.EvidenceId
import com.jarvis.core.orchestration.LexicalClaimSupportVerifier
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClaimSupportVerifierTest {
    private val verifier = LexicalClaimSupportVerifier()

    @Test
    fun `requires one cited passage to contain enough claim terms`() {
        val first = EvidenceId("first")
        val second = EvidenceId("second")
        val report = verifier.verify(
            listOf(Claim("The local Android application stores private documents securely", setOf(first, second))),
            mapOf(
                first to "The local Android application displays a home screen.",
                second to "The application securely manages network requests."
            )
        )
        assertFalse(report.supported)
        assertFalse(report.assessments.single().supported)
    }

    @Test
    fun `normalizes a bounded English and Hinglish paraphrase vocabulary`() {
        val evidence = EvidenceId("paraphrase")
        val report = verifier.verify(
            listOf(Claim("JARVIS app phone mein selected files save karta hai", setOf(evidence))),
            mapOf(evidence to "The JARVIS application stores selected documents on the device.")
        )
        assertTrue(report.supported)
    }

    @Test
    fun `does not accept shared nouns when the key action is unrelated`() {
        val evidence = EvidenceId("evidence")
        val report = verifier.verify(
            listOf(Claim("The app encrypts all documents", setOf(evidence))),
            mapOf(evidence to "The app stores selected documents locally.")
        )
        assertFalse(report.supported)
    }

    @Test
    fun `accepts sufficient overlap within one cited passage`() {
        val evidence = EvidenceId("evidence")
        val report = verifier.verify(
            listOf(Claim("The local Android application stores selected documents", setOf(evidence))),
            mapOf(evidence to "The local Android application stores selected documents on the device.")
        )
        assertTrue(report.supported)
    }
}
