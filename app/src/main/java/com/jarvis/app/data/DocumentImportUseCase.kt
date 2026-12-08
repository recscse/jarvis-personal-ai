package com.jarvis.app.data

import android.content.ContentResolver
import android.net.Uri
import com.jarvis.core.documents.DocumentIngestionResult
import com.jarvis.core.documents.DocumentIngestionService
import com.jarvis.core.documents.DocumentSource
import com.jarvis.core.documents.ExtractedDocument
import com.jarvis.core.documents.TextDocumentExtractor
import com.jarvis.core.domain.SourceId
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant

sealed interface DocumentImportOutcome {
    data class Indexed(val selected: SelectedDocument, val result: DocumentIngestionResult) : DocumentImportOutcome
}

/** Imports only a URI explicitly selected by the user through the Storage Access Framework. */
class DocumentImportUseCase(
    contentResolver: ContentResolver,
    private val documentRepository: RoomDocumentRepository,
    private val pdfExtractor: PdfDocumentExtractor,
    private val textExtractor: TextDocumentExtractor = TextDocumentExtractor(),
    private val ingestionService: DocumentIngestionService = DocumentIngestionService(documentRepository)
) {
    private val safAccess = SafDocumentAccess(contentResolver)

    suspend fun import(uri: Uri): DocumentImportOutcome {
        val (selected, bytes) = safAccess.inspectAndRead(uri)
        safAccess.persistReadPermission(uri)

        val source = DocumentSource(
            id = SourceId(sha256(uri.toString()).take(32)),
            displayName = selected.displayName,
            mediaType = selected.mediaType,
            byteSize = selected.byteSize,
            contentSha256 = selected.contentSha256,
            importedAt = Instant.now()
        )
        val extracted: ExtractedDocument = when (selected.mediaType) {
            com.jarvis.core.documents.SupportedDocumentType.PDF -> pdfExtractor.extract(source, bytes)
            com.jarvis.core.documents.SupportedDocumentType.TEXT,
            com.jarvis.core.documents.SupportedDocumentType.MARKDOWN -> textExtractor.extract(source, bytes)
        }
        return DocumentImportOutcome.Indexed(selected, ingestionService.ingest(extracted))
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
