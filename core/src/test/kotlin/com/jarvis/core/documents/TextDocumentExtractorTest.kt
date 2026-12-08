package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TextDocumentExtractorTest {
    private fun source(type: SupportedDocumentType) = DocumentSource(
        id = SourceId("text-source"), displayName = "source.${if (type == SupportedDocumentType.MARKDOWN) "md" else "txt"}",
        mediaType = type, byteSize = 0, contentSha256 = "c".repeat(64),
        importedAt = Instant.parse("2026-12-09T00:00:00Z")
    )

    @Test fun plainTextSplitsParagraphsAndPreservesOriginalOffsets() {
        val text = "  First paragraph.\r\nContinued.\r\n\r\nSecond paragraph.  \r\n"
        val blocks = TextDocumentExtractor().extract(source(SupportedDocumentType.TEXT), text.toByteArray()).blocks
        assertEquals(2, blocks.size)
        assertEquals("First paragraph.\r\nContinued.", blocks[0].text)
        assertEquals(text.substring(text.indexOf("First"), text.indexOf("\r\n\r\n")), blocks[0].text)
        assertEquals("Second paragraph.", blocks[1].text)
    }

    @Test fun markdownTracksNestedHeadingPathAndFencedCodeAsOneBlock() {
        val markdown = "# Guide\n\nIntro text.\n\n## Setup\n\nRun this:\n\n```kotlin\nval answer = 42\n\nprintln(answer)\n```\n\n### Verify\n\nDone."
        val blocks = TextDocumentExtractor().extract(source(SupportedDocumentType.MARKDOWN), markdown.toByteArray()).blocks
        assertEquals(listOf("Guide"), blocks[0].locator.headingPath)
        assertEquals(listOf("Guide", "Setup"), blocks[1].locator.headingPath)
        assertEquals(true, blocks[2].text.contains("val answer = 42\n\nprintln(answer)"))
        assertEquals(listOf("Guide", "Setup"), blocks[2].locator.headingPath)
        assertEquals(listOf("Guide", "Setup", "Verify"), blocks[3].locator.headingPath)
    }

    @Test fun rejectsPdfAndMalformedUtf8() {
        assertFailsWith<IllegalArgumentException> {
            TextDocumentExtractor().extract(source(SupportedDocumentType.PDF), byteArrayOf())
        }
        assertFailsWith<Exception> {
            TextDocumentExtractor().extract(source(SupportedDocumentType.TEXT), byteArrayOf(0xC3.toByte(), 0x28))
        }
    }
}
