package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Atomic persistence boundary for an imported source and all of its derived passages. */
interface DocumentRepository {
    suspend fun findById(sourceId: SourceId): IndexedDocument?
    suspend fun findByContentSha256(contentSha256: String): IndexedDocument?
    /** Returns false when another ingestion already registered this source or content hash. */
    suspend fun saveIfAbsent(source: DocumentSource, passages: List<PassageChunk>): Boolean
}

data class IndexedDocument(
    val source: DocumentSource,
    val passageCount: Int
) {
    init { require(passageCount > 0) }
}

sealed interface DocumentIngestionResult {
    data class Imported(val source: DocumentSource, val passageCount: Int) : DocumentIngestionResult
    data class AlreadyIndexed(val existing: IndexedDocument) : DocumentIngestionResult
    data class SourceChanged(val sourceId: SourceId, val existingSha256: String, val incomingSha256: String) : DocumentIngestionResult
}

/**
 * Coordinates deterministic extraction output, chunking and atomic persistence.
 * The repository must commit source metadata and all passages in one transaction.
 */
class DocumentIngestionService(
    private val repository: DocumentRepository,
    private val chunker: PassageChunker = PassageChunker()
) {
    suspend fun ingest(document: ExtractedDocument): DocumentIngestionResult {
        val existingById = repository.findById(document.source.id)
        if (existingById != null) {
            return if (existingById.source.contentSha256.equals(document.source.contentSha256, ignoreCase = true)) {
                DocumentIngestionResult.AlreadyIndexed(existingById)
            } else {
                DocumentIngestionResult.SourceChanged(
                    sourceId = document.source.id,
                    existingSha256 = existingById.source.contentSha256,
                    incomingSha256 = document.source.contentSha256
                )
            }
        }

        val duplicateContent = repository.findByContentSha256(document.source.contentSha256)
        if (duplicateContent != null) return DocumentIngestionResult.AlreadyIndexed(duplicateContent)

        val passages = chunker.chunk(document)
        validatePassages(document, passages)
        if (repository.saveIfAbsent(document.source, passages)) {
            return DocumentIngestionResult.Imported(document.source, passages.size)
        }

        // A concurrent ingestion may have won the unique-key race after the initial lookups.
        val racedSource = repository.findById(document.source.id)
        if (racedSource != null) {
            return if (racedSource.source.contentSha256.equals(document.source.contentSha256, ignoreCase = true)) {
                DocumentIngestionResult.AlreadyIndexed(racedSource)
            } else {
                DocumentIngestionResult.SourceChanged(
                    document.source.id, racedSource.source.contentSha256, document.source.contentSha256
                )
            }
        }
        repository.findByContentSha256(document.source.contentSha256)?.let {
            return DocumentIngestionResult.AlreadyIndexed(it)
        }
        error("Document ingestion was rejected by the repository but no duplicate source was found")
    }

    private fun validatePassages(document: ExtractedDocument, passages: List<PassageChunk>) {
        require(passages.isNotEmpty()) { "A document must produce at least one searchable passage" }
        require(passages.map { it.id }.distinct().size == passages.size) { "Passage IDs must be unique" }
        passages.forEachIndexed { index, passage ->
            require(passage.sourceId == document.source.id) { "Passage belongs to a different source" }
            require(passage.ordinal == index) { "Passage ordinals must be contiguous and ordered" }
            require(passage.textSha256.equals(sha256(passage.text), ignoreCase = true)) {
                "Passage hash does not match its text"
            }
            val sourceBlock = document.blocks.singleOrNull { it.locator == passage.locator }
                ?: error("Passage locator does not resolve to exactly one extracted block")
            require(passage.endOffsetExclusive <= sourceBlock.text.length) { "Passage range exceeds its source block" }
            require(sourceBlock.text.substring(passage.startOffset, passage.endOffsetExclusive) == passage.text) {
                "Passage text does not match its source range"
            }
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
