package com.jarvis.core.voice

import com.jarvis.core.documents.PassageSearchResult
import com.jarvis.core.documents.RetrievedPassage
import com.jarvis.core.documents.SourceLocator
import com.jarvis.core.domain.SourceId
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class VoiceSearchResponseFormatterTest {
    @Test
    fun `empty retrieval produces an honest no-match response`() {
        val response = VoiceSearchResponseFormatter().format(PassageSearchResult("query", listOf("query"), emptyList()))
        assertContains(response, "could not find a matching passage")
    }

    @Test
    fun `response speaks the best passage with its source and page`() {
        val result = PassageSearchResult(
            query = "release process",
            queryTerms = listOf("release", "process"),
            passages = listOf(passage(text = "The release process requires an approval.", page = 4))
        )
        val response = VoiceSearchResponseFormatter().format(result)
        assertContains(response, "release-notes.pdf")
        assertContains(response, "page 4")
        assertContains(response, "The passage says: The release process requires an approval.")
    }

    @Test
    fun `spoken excerpt is bounded`() {
        val longText = "word ".repeat(500)
        val result = PassageSearchResult("query", listOf("query"), listOf(passage(longText, page = 1)))
        val response = VoiceSearchResponseFormatter(maxExcerptCharacters = 100).format(result)
        val excerpt = response.substringAfter("The passage says: ")
        assertEquals(100, excerpt.length)
    }

    @Test
    fun `excerpt limit is constrained`() {
        assertFailsWith<IllegalArgumentException> { VoiceSearchResponseFormatter(20) }
    }

    private fun passage(text: String, page: Int) = RetrievedPassage(
        passageId = "p-1",
        sourceId = SourceId("source-1"),
        sourceDisplayName = "release-notes.pdf",
        locator = SourceLocator(pageNumber = page, blockIndex = 0),
        ordinal = 0,
        text = text,
        score = 10.0,
        matchedTerms = listOf("release")
    )
}
