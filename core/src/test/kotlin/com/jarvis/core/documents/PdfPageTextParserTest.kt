package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PdfPageTextParserTest {
    private fun source(type: SupportedDocumentType = SupportedDocumentType.PDF) = DocumentSource(
        id = SourceId("pdf-source"), displayName = "report.pdf", mediaType = type,
        byteSize = 100, contentSha256 = "d".repeat(64),
        importedAt = Instant.parse("2026-12-09T00:00:00Z")
    )

    @Test fun splitsPageParagraphsAndPreservesOneBasedPageProvenance() {
        val extracted = PdfPageTextParser().parse(
            source(),
            listOf(
                PdfPageText(2, "Second page paragraph."),
                PdfPageText(1, "First paragraph.\n\nSecond paragraph."),
                PdfPageText(3, " \n \n")
            )
        )
        assertEquals(3, extracted.blocks.size)
        assertEquals(listOf(1, 1, 2), extracted.blocks.map { it.locator.pageNumber })
        assertEquals(listOf(0, 1, 2), extracted.blocks.map { it.locator.blockIndex })
        assertEquals(listOf("First paragraph.", "Second paragraph.", "Second page paragraph."), extracted.blocks.map { it.text })
    }

    @Test fun rejectsNonPdfSourcesAndImageOnlyDocuments() {
        assertFailsWith<IllegalArgumentException> {
            PdfPageTextParser().parse(source(SupportedDocumentType.TEXT), listOf(PdfPageText(1, "text")))
        }
        assertFailsWith<NoExtractablePdfTextException> {
            PdfPageTextParser().parse(source(), listOf(PdfPageText(1, "  "), PdfPageText(2, "\n")))
        }
    }

    @Test fun rejectsDuplicatePageNumbers() {
        assertFailsWith<IllegalArgumentException> {
            PdfPageTextParser().parse(source(), listOf(PdfPageText(1, "A"), PdfPageText(1, "B")))
        }
    }
}
