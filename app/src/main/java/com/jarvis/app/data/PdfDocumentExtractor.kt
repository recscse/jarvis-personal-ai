package com.jarvis.app.data

import android.content.Context
import com.jarvis.core.documents.DocumentSource
import com.jarvis.core.documents.ExtractedDocument
import com.jarvis.core.documents.PdfPageText
import com.jarvis.core.documents.PdfPageTextParser
import com.jarvis.core.documents.SupportedDocumentType
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream

/** Extracts selectable PDF text page-by-page. Image-only/scanned PDFs are deliberately not OCR'd. */
class PdfDocumentExtractor(
    context: Context,
    private val pageParser: PdfPageTextParser = PdfPageTextParser()
) {
    init { PDFBoxResourceLoader.init(context.applicationContext) }

    fun extract(source: DocumentSource, bytes: ByteArray): ExtractedDocument {
        require(source.mediaType == SupportedDocumentType.PDF) { "PDF extractor requires a PDF source" }
        require(bytes.isNotEmpty()) { "PDF is empty" }

        PDDocument.load(ByteArrayInputStream(bytes)).use { document ->
            val pageCount = document.numberOfPages
            require(pageCount in 1..MAX_PAGES) { "PDF page count exceeds the supported limit of $MAX_PAGES" }
            var totalCharacters = 0L
            val pages = (1..pageCount).map { pageNumber ->
                val stripper = PDFTextStripper().apply {
                    startPage = pageNumber
                    endPage = pageNumber
                    sortByPosition = true
                }
                val text = stripper.getText(document)
                totalCharacters += text.length
                require(totalCharacters <= MAX_EXTRACTED_CHARACTERS) {
                    "PDF extracted text exceeds the supported 10-million-character limit"
                }
                PdfPageText(pageNumber, text)
            }
            return pageParser.parse(source, pages)
        }
    }

    private companion object {
        const val MAX_PAGES = 2_000
        const val MAX_EXTRACTED_CHARACTERS = 10_000_000L
    }
}
