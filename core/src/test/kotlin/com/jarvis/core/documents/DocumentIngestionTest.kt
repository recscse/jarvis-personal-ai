package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.coroutines.startCoroutine

class DocumentIngestionTest {
    private class FakeDocumentRepository : DocumentRepository {
        private val documents = linkedMapOf<SourceId, IndexedDocument>()
        private val hashes = mutableMapOf<String, SourceId>()
        var saveCount = 0
        var simulateConcurrentInsert = false

        override suspend fun findById(sourceId: SourceId): IndexedDocument? = documents[sourceId]

        override suspend fun findByContentSha256(contentSha256: String): IndexedDocument? =
            hashes[contentSha256.lowercase()]?.let(documents::get)

        override suspend fun saveIfAbsent(source: DocumentSource, passages: List<PassageChunk>): Boolean {
            if (simulateConcurrentInsert) {
                simulateConcurrentInsert = false
                documents[source.id] = IndexedDocument(source, passages.size)
                hashes[source.contentSha256.lowercase()] = source.id
                saveCount++
                return false
            }
            if (source.id in documents || source.contentSha256.lowercase() in hashes) return false
            documents[source.id] = IndexedDocument(source, passages.size)
            hashes[source.contentSha256.lowercase()] = source.id
            saveCount++
            return true
        }
    }

    private fun document(id: String = "doc-1", name: String = "notes.txt", content: String = "First paragraph.\n\nSecond paragraph.", hash: String = "a".repeat(64)) =
        ExtractedDocument(
            source = DocumentSource(
                id = SourceId(id), displayName = name, mediaType = SupportedDocumentType.TEXT,
                byteSize = content.toByteArray().size.toLong(), contentSha256 = hash,
                importedAt = Instant.parse("2026-12-09T00:00:00Z")
            ),
            blocks = content.split("\n\n").mapIndexed { index, text ->
                ExtractedBlock(SourceLocator(blockIndex = index), text)
            }
        )

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : kotlin.coroutines.Continuation<T> {
            override val context = kotlin.coroutines.EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        return outcome!!.getOrThrow()
    }

    @Test fun importsSourceAndPassagesAtomicallyThroughRepositoryBoundary() = runSuspend {
        val repository = FakeDocumentRepository()
        val result = DocumentIngestionService(repository).ingest(document())
        val imported = assertIs<DocumentIngestionResult.Imported>(result)
        assertEquals(2, imported.passageCount)
        assertEquals(1, repository.saveCount)
    }

    @Test fun repeatedImportOfSameSourceAndContentIsIdempotent() = runSuspend {
        val repository = FakeDocumentRepository()
        val service = DocumentIngestionService(repository)
        service.ingest(document())
        val result = service.ingest(document())
        assertIs<DocumentIngestionResult.AlreadyIndexed>(result)
        assertEquals(1, repository.saveCount)
    }

    @Test fun sameContentUnderDifferentSourceIdIsDeduplicated() = runSuspend {
        val repository = FakeDocumentRepository()
        val service = DocumentIngestionService(repository)
        service.ingest(document())
        val result = service.ingest(document(id = "doc-2", name = "renamed.txt"))
        assertIs<DocumentIngestionResult.AlreadyIndexed>(result)
        assertEquals("doc-1", result.existing.source.id.value)
        assertEquals(1, repository.saveCount)
    }

    @Test fun concurrentDuplicateInsertIsResolvedByReadingTheWinningRecord() = runSuspend {
        val repository = FakeDocumentRepository().apply { simulateConcurrentInsert = true }
        val result = DocumentIngestionService(repository).ingest(document())
        assertIs<DocumentIngestionResult.AlreadyIndexed>(result)
        assertEquals(1, repository.saveCount)
    }

    @Test fun changedContentForAnExistingSourceIsReportedInsteadOfSilentlyOverwritten() = runSuspend {
        val repository = FakeDocumentRepository()
        val service = DocumentIngestionService(repository)
        service.ingest(document())
        val result = service.ingest(document(content = "Updated source content.", hash = "b".repeat(64)))
        assertIs<DocumentIngestionResult.SourceChanged>(result)
        assertEquals(1, repository.saveCount)
    }
}
