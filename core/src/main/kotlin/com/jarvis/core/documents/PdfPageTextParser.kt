package com.jarvis.core.documents

/** Text extracted from one PDF page. Page numbers are one-based to match the source document. */
data class PdfPageText(
    val pageNumber: Int,
    val text: String
) {
    init { require(pageNumber > 0) { "PDF page numbers are one-based" } }
}

class NoExtractablePdfTextException(message: String) : IllegalArgumentException(message)

/** Converts page-scoped PDF text into source-addressable blocks without pretending scanned pages have text. */
class PdfPageTextParser {
    fun parse(source: DocumentSource, pages: List<PdfPageText>): ExtractedDocument {
        require(source.mediaType == SupportedDocumentType.PDF) { "PDF parser requires a PDF source" }
        require(pages.map { it.pageNumber }.distinct().size == pages.size) { "PDF page numbers must be unique" }

        val blocks = mutableListOf<ExtractedBlock>()
        pages.sortedBy { it.pageNumber }.forEach { page ->
            splitParagraphs(page.text).forEach { paragraph ->
                blocks += ExtractedBlock(
                    locator = SourceLocator(pageNumber = page.pageNumber, blockIndex = blocks.size),
                    text = paragraph
                )
            }
        }
        if (blocks.isEmpty()) {
            throw NoExtractablePdfTextException(
                "No selectable text was found in this PDF. It may be scanned or image-only; OCR is not enabled."
            )
        }
        return ExtractedDocument(source, blocks)
    }

    private fun splitParagraphs(pageText: String): List<String> =
        pageText.replace("\r\n", "\n").replace('\r', '\n')
            .split(Regex("\\n[\\t ]*\\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
