package com.jarvis.core.model

import com.jarvis.core.documents.DocumentEvidenceRepository
import com.jarvis.core.documents.PassageEvidenceLookupService
import com.jarvis.core.documents.SourceLocator
import com.jarvis.core.documents.StoredPassageEvidence
import com.jarvis.core.domain.EvidenceId
import com.jarvis.core.domain.SourceId
import kotlinx.coroutines.runBlocking
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AnswerGenerationServiceTest {
    private val passageText = "The local-first application stores selected documents on the device."

    private fun sha(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun storedEvidence(id: String = "p-1") = StoredPassageEvidence(
        passageId = id,
        sourceId = SourceId("source-1"),
        sourceDisplayName = "architecture.pdf",
        sourceMediaType = "PDF",
        sourceContentSha256 = "a".repeat(64),
        locator = SourceLocator(pageNumber = 6, blockIndex = 1),
        ordinal = 4,
        text = passageText,
        textSha256 = sha(passageText)
    )

    private class FakeEvidenceRepository(private val values: Map<String, StoredPassageEvidence>) : DocumentEvidenceRepository {
        override suspend fun findEvidence(passageId: String) = values[passageId]
    }

    private class FixedGateway(private val draft: ModelAnswerDraft) : ModelGateway {
        var calls = 0
        var receivedEvidenceCount = 0
        override suspend fun generateAnswer(request: ModelAnswerRequest): ModelAnswerDraft {
            calls++
            receivedEvidenceCount = request.evidence.size
            return draft
        }
    }

    private fun service(gateway: ModelGateway, records: Map<String, StoredPassageEvidence> = mapOf("p-1" to storedEvidence())) =
        AnswerGenerationService(PassageEvidenceLookupService(FakeEvidenceRepository(records)), gateway)

    @Test
    fun `accepts structured claims that cite verified persisted evidence`() = runBlocking {
        val gateway = DeterministicExtractiveModelGateway()
        val result = service(gateway).answer("Where are selected documents stored?", listOf("p-1"))

        assertEquals(AnswerGenerationStatus.EVIDENCE_VERIFICATION_VALIDATED, result.status)
        assertTrue(result.citationsStructurallyValid)
        assertEquals(setOf(EvidenceId("p-1")), result.claims.single().evidenceIds)
        assertEquals("block=1; page=6", result.evidence[EvidenceId("p-1")]?.locator)
    }

    @Test
    fun `does not call model when evidence ID is missing`() = runBlocking {
        val gateway = FixedGateway(ModelAnswerDraft(emptyList()))
        val result = service(gateway, emptyMap()).answer("Question", listOf("invented"))

        assertEquals(AnswerGenerationStatus.EVIDENCE_INCOMPLETE, result.status)
        assertEquals(listOf("invented"), result.missingEvidenceIds)
        assertEquals(0, gateway.calls)
    }

    @Test
    fun `rejects claims without evidence references`() = runBlocking {
        val gateway = FixedGateway(ModelAnswerDraft(listOf(ModelAnswerClaim("An unsupported statement", emptySet()))))
        val result = service(gateway).answer("Question", listOf("p-1"))

        assertEquals(AnswerGenerationStatus.CITATIONS_REJECTED, result.status)
        assertFalse(result.citationsStructurallyValid)
    }

    @Test
    fun `rejects a structurally valid citation whose passage does not support the claim terms`() = runBlocking {
        val gateway = FixedGateway(ModelAnswerDraft(listOf(
            ModelAnswerClaim("Quantum computers cure every medical condition", setOf(EvidenceId("p-1")))
        )))
        val result = service(gateway).answer("Question", listOf("p-1"))

        assertEquals(AnswerGenerationStatus.CLAIM_SUPPORT_REJECTED, result.status)
        assertTrue(result.citationsStructurallyValid)
        assertFalse(result.claimsLexicallySupported)
    }

    @Test
    fun `rejects model references to evidence outside the supplied verified context`() = runBlocking {
        val gateway = FixedGateway(ModelAnswerDraft(listOf(
            ModelAnswerClaim("A statement", setOf(EvidenceId("not-provided")))
        )))
        val result = service(gateway).answer("Question", listOf("p-1"))

        assertEquals(AnswerGenerationStatus.CITATIONS_REJECTED, result.status)
        assertTrue(result.rejectionReason.orEmpty().contains("unknown evidence"))
    }

    @Test
    fun `rejects malformed and oversized model outputs`() = runBlocking {
        val blank = FixedGateway(ModelAnswerDraft(listOf(ModelAnswerClaim(" ", setOf(EvidenceId("p-1"))))))
        val blankResult = service(blank).answer("Question", listOf("p-1"))
        assertEquals(AnswerGenerationStatus.MODEL_OUTPUT_REJECTED, blankResult.status)

        val tooMany = FixedGateway(ModelAnswerDraft((1..2).map {
            ModelAnswerClaim("claim $it", setOf(EvidenceId("p-1")))
        }))
        val tooManyResult = service(tooMany).answer("Question", listOf("p-1"), maxClaims = 1)
        assertEquals(AnswerGenerationStatus.MODEL_OUTPUT_REJECTED, tooManyResult.status)
    }

    @Test
    fun `empty evidence returns without invoking model`() = runBlocking {
        val gateway = FixedGateway(ModelAnswerDraft(emptyList()))
        val result = service(gateway).answer("Question", emptyList())

        assertEquals(AnswerGenerationStatus.NO_EVIDENCE, result.status)
        assertEquals(0, gateway.calls)
    }
    @Test
    fun `rejects an answer claim explicitly contradicted by its cited passage`() = runBlocking {
        val sourceText = "The app does not store documents locally."
        val source = storedEvidence().copy(text = sourceText, textSha256 = sha(sourceText))
        val gateway = FixedGateway(ModelAnswerDraft(listOf(
            ModelAnswerClaim("The app stores documents locally.", setOf(EvidenceId("p-1")))
        )))
        val result = service(gateway, mapOf("p-1" to source)).answer("Where are documents stored?", listOf("p-1"))

        assertEquals(AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED, result.status)
        assertTrue(result.citationsStructurallyValid)
        assertTrue(result.claimsLexicallySupported)
        assertFalse(result.claimsEvidenceValidated)
        assertEquals("CONTRADICTED", result.claimEvidenceReport?.assessments?.single()?.verdict?.name)
    }

    @Test
    fun `marks mixed supporting and contradictory sources ambiguous`() = runBlocking {
        val positiveText = "The service supports offline operation."
        val negativeText = "The service does not support offline operation."
        val positive = storedEvidence("p-1").copy(text = positiveText, textSha256 = sha(positiveText))
        val negative = storedEvidence("p-2").copy(text = negativeText, textSha256 = sha(negativeText))
        val gateway = FixedGateway(ModelAnswerDraft(listOf(
            ModelAnswerClaim("The service supports offline operation.", setOf(EvidenceId("p-1"), EvidenceId("p-2")))
        )))
        val result = service(gateway, mapOf("p-1" to positive, "p-2" to negative))
            .answer("Does it support offline operation?", listOf("p-1", "p-2"))

        assertEquals(AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED, result.status)
        assertEquals("AMBIGUOUS", result.claimEvidenceReport?.assessments?.single()?.verdict?.name)
    }

    @Test
    fun `answer service detects contradiction omitted from model citations`() = runBlocking {
        val positiveText = "The service supports offline operation."
        val negativeText = "The service does not support offline operation."
        val positive = storedEvidence("p-1").copy(text = positiveText, textSha256 = sha(positiveText))
        val negative = storedEvidence("p-2").copy(text = negativeText, textSha256 = sha(negativeText))
        val gateway = FixedGateway(ModelAnswerDraft(listOf(
            ModelAnswerClaim("The service supports offline operation.", setOf(EvidenceId("p-1")))
        )))
        val result = service(gateway, mapOf("p-1" to positive, "p-2" to negative))
            .answer("Does it support offline operation?", listOf("p-1", "p-2"))

        assertEquals(AnswerGenerationStatus.EVIDENCE_VERIFICATION_REJECTED, result.status)
        assertEquals("AMBIGUOUS", result.claimEvidenceReport?.assessments?.single()?.verdict?.name)
        assertEquals(setOf(EvidenceId("p-2")), result.claimEvidenceReport?.assessments?.single()?.contradictingEvidenceIds)
    }

}
