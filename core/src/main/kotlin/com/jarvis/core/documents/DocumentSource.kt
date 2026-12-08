package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.time.Instant

/** Platform-independent metadata for a document explicitly selected by the user. */
data class DocumentSource(
    val id: SourceId,
    val displayName: String,
    val mediaType: SupportedDocumentType,
    val byteSize: Long,
    val contentSha256: String,
    val importedAt: Instant
) {
    init {
        require(displayName.isNotBlank()) { "Document display name must not be blank" }
        require(byteSize >= 0) { "Document size cannot be negative" }
        require(contentSha256.matches(Regex("[a-fA-F0-9]{64}"))) { "Expected a SHA-256 hex digest" }
    }
}

enum class SupportedDocumentType(val mediaTypes: Set<String>) {
    PDF(setOf("application/pdf")),
    TEXT(setOf("text/plain")),
    MARKDOWN(setOf("text/markdown", "text/x-markdown"));

    companion object {
        fun fromMediaType(value: String): SupportedDocumentType? =
            entries.firstOrNull { value.lowercase() in it.mediaTypes }
    }
}

/** Stable location in the original source; PDF pages and Markdown heading paths are optional. */
data class SourceLocator(
    val pageNumber: Int? = null,
    val headingPath: List<String> = emptyList(),
    val blockIndex: Int
) {
    init {
        require(pageNumber == null || pageNumber > 0) { "Page numbers are one-based" }
        require(blockIndex >= 0) { "Block index cannot be negative" }
        require(headingPath.none { it.isBlank() }) { "Heading path cannot contain blank entries" }
    }
}

data class ExtractedBlock(
    val locator: SourceLocator,
    val text: String
) {
    init { require(text.isNotBlank()) { "Extracted blocks must contain text" } }
}

data class ExtractedDocument(
    val source: DocumentSource,
    val blocks: List<ExtractedBlock>
) {
    init {
        require(blocks.isNotEmpty()) { "An extracted document must contain at least one text block" }
        require(blocks.map { it.locator.blockIndex }.distinct().size == blocks.size) {
            "Block indexes must be unique within a document"
        }
    }
}

data class PassageChunk(
    val id: String,
    val sourceId: SourceId,
    val locator: SourceLocator,
    val ordinal: Int,
    val text: String,
    val startOffset: Int,
    val endOffsetExclusive: Int,
    val textSha256: String
) {
    init {
        require(id.isNotBlank())
        require(ordinal >= 0)
        require(text.isNotBlank())
        require(startOffset >= 0 && endOffsetExclusive > startOffset)
        require(endOffsetExclusive - startOffset == text.length)
        require(textSha256.matches(Regex("[a-fA-F0-9]{64}")))
    }
}
