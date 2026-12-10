package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import kotlinx.coroutines.runBlocking
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PassageEvidenceLookupServiceTest {
    private class FakeRepository(private val records: Map<String, StoredPassageEvidence>) : DocumentEvidenceRepository {
        val requested = mutableListOf<String>()
        override suspend fun findEvidence(passageId: String): StoredPassageEvidence? {
            requested += passageId
            return records[passageId]
        }
    }

    private fun hash(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private fun evidence(id: String = "p1", text: String = "The verified source passage.") =
        StoredPassageEvidence(
            passageId = id,
            sourceId = SourceId("source-1"),
            sourceDisplayName = "manual.pdf",
            sourceMediaType = "PDF",
            sourceContentSha256 = "a".repeat(64),
            locator = SourceLocator(pageNumber = 4, blockIndex = 2),
            ordinal = 7,
            text = text,
            textSha256 = hash(text)
        )

    @Test
    fun `returns only hash-verified passage evidence with provenance`() = runBlocking {
        val repository = FakeRepository(mapOf("p1" to evidence()))

        val result = PassageEvidenceLookupService(repository).lookup(listOf("p1"))

        assertTrue(result.complete)
        assertEquals("manual.pdf", result.verified.single().sourceDisplayName)
        assertEquals(4, result.verified.single().locator.pageNumber)
        assertEquals("The verified source passage.", result.verified.single().text)
    }

    @Test
    fun `reports unknown evidence IDs instead of accepting model supplied content`() = runBlocking {
        val result = PassageEvidenceLookupService(FakeRepository(emptyMap())).lookup(listOf("invented-id"))

        assertFalse(result.complete)
        assertEquals(listOf("invented-id"), result.missingIds)
        assertTrue(result.verified.isEmpty())
    }

    @Test
    fun `rejects passage whose persisted text no longer matches its hash`() = runBlocking {
        val tampered = evidence().copy(text = "Modified after indexing")
        val result = PassageEvidenceLookupService(FakeRepository(mapOf("p1" to tampered))).lookup(listOf("p1"))

        assertEquals(listOf("p1"), result.invalidIds)
        assertTrue(result.verified.isEmpty())
    }

    @Test
    fun `rejects a repository record whose ID does not match the requested ID`() = runBlocking {
        val result = PassageEvidenceLookupService(FakeRepository(mapOf("requested" to evidence("different"))))
            .lookup(listOf("requested"))

        assertEquals(listOf("requested"), result.invalidIds)
        assertTrue(result.verified.isEmpty())
    }

    @Test
    fun `deduplicates requested IDs and rejects malformed source fingerprints`() = runBlocking {
        val malformed = evidence().copy(sourceContentSha256 = "not-a-hash")
        val repository = FakeRepository(mapOf("p1" to malformed))
        val result = PassageEvidenceLookupService(repository).lookup(listOf("p1", "p1"))

        assertEquals(listOf("p1"), repository.requested)
        assertEquals(listOf("p1"), result.invalidIds)
    }
}
