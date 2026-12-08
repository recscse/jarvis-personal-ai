package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PassageChunkerTest {
    private fun document(text: String): ExtractedDocument = ExtractedDocument(
        source = DocumentSource(
            id = SourceId("source-1"),
            displayName = "notes.txt",
            mediaType = SupportedDocumentType.TEXT,
            byteSize = text.toByteArray().size.toLong(),
            contentSha256 = "a".repeat(64),
            importedAt = Instant.parse("2026-12-09T00:00:00Z")
        ),
        blocks = listOf(ExtractedBlock(SourceLocator(blockIndex = 0), text))
    )

    @Test
    fun `short document produces one exact passage`() {
        val text = "A short source passage."
        val chunks = PassageChunker().chunk(document(text))
        assertEquals(1, chunks.size)
        assertEquals(text, chunks.single().text)
        assertEquals(0, chunks.single().startOffset)
        assertEquals(text.length, chunks.single().endOffsetExclusive)
    }

    @Test
    fun `long document chunks stay within limit and retain valid offsets`() {
        val text = (1..80).joinToString(" ") { "Sentence $it contains useful source material." }
        val chunks = PassageChunker(maxCharacters = 240, overlapCharacters = 32).chunk(document(text))
        assertTrue(chunks.size > 1)
        chunks.forEach { chunk ->
            assertTrue(chunk.text.length <= 240)
            assertEquals(chunk.text, text.substring(chunk.startOffset, chunk.endOffsetExclusive))
            assertEquals("source-1", chunk.sourceId.value)
        }
    }

    @Test
    fun `overlap preserves shared context between adjacent chunks`() {
        val text = (1..40).joinToString(" ") { "Paragraph$it has context." }
        val chunks = PassageChunker(maxCharacters = 180, overlapCharacters = 40).chunk(document(text))
        assertTrue(chunks.size > 1)
        assertTrue(chunks.zipWithNext().any { (left, right) -> right.startOffset < left.endOffsetExclusive })
    }

    @Test
    fun `empty extracted document and invalid chunk settings are rejected`() {
        assertFailsWith<IllegalArgumentException> {
            ExtractedDocument(document("ok").source, emptyList())
        }
        assertFailsWith<IllegalArgumentException> { PassageChunker(maxCharacters = 100, overlapCharacters = 100) }
    }
}
