package com.jarvis.core.documents

import com.jarvis.core.domain.SourceId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PassageSearchServiceTest {
    private class FakeRepository(private val candidates: List<PassageSearchCandidate>) : PassageSearchRepository {
        var lastQuery: String? = null
        var lastLimit: Int? = null

        override suspend fun searchCandidates(ftsQuery: String, limit: Int): List<PassageSearchCandidate> {
            lastQuery = ftsQuery
            lastLimit = limit
            return candidates
        }
    }

    private fun candidate(id: String, name: String, text: String, ordinal: Int = 0) =
        PassageSearchCandidate(
            passageId = id,
            sourceId = SourceId("source-$id"),
            sourceDisplayName = name,
            locator = SourceLocator(pageNumber = 3, blockIndex = ordinal),
            ordinal = ordinal,
            text = text
        )

    @Test
    fun `ranks passages by term coverage and phrase match while preserving provenance`() = runBlocking {
        val repository = FakeRepository(listOf(
            candidate("a", "Guide.pdf", "A local catalogue retrieves relevant passages for local files and search."),
            candidate("b", "Manual.md", "The local search index retrieves relevant passages from documents."),
            candidate("c", "Other.txt", "Search engines index websites, not this local file.")
        ))

        val result = PassageSearchService(repository).search("local search index")

        assertEquals(listOf("local", "search", "index"), result.queryTerms)
        assertEquals("b", result.passages.first().passageId)
        assertEquals("Manual.md", result.passages.first().sourceDisplayName)
        assertEquals(3, result.passages.first().locator.pageNumber)
        assertEquals("\"local\" OR \"search\" OR \"index\"", repository.lastQuery)
        assertEquals(PassageSearchService.MAX_CANDIDATES, repository.lastLimit)
    }

    @Test
    fun `empty and punctuation-only queries do not call repository`() = runBlocking {
        val repository = FakeRepository(emptyList())
        val service = PassageSearchService(repository)

        assertTrue(service.search("   !!! ").passages.isEmpty())
        assertEquals(null, repository.lastQuery)
    }

    @Test
    fun `query is tokenized before constructing FTS expression`() = runBlocking {
        val repository = FakeRepository(listOf(candidate("a", "A", "java kotlin android")))

        PassageSearchService(repository).search("Java \" OR * Kotlin")

        assertEquals("\"java\" OR \"or\" OR \"kotlin\"", repository.lastQuery)
    }

    @Test
    fun `result limit is clamped and duplicate candidates are removed`() = runBlocking {
        val repeated = candidate("same", "A", "local search result")
        val repository = FakeRepository(listOf(repeated, repeated))

        val result = PassageSearchService(repository).search("local search", limit = 500)

        assertEquals(1, result.passages.size)
    }
}
