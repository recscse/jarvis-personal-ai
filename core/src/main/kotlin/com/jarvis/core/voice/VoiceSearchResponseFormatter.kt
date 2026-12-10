package com.jarvis.core.voice

import com.jarvis.core.documents.PassageSearchResult

/** Formats only retrieved source material; it does not invent or synthesize an answer. */
class VoiceSearchResponseFormatter(private val maxExcerptCharacters: Int = 420) {
    init {
        require(maxExcerptCharacters in 80..2_000) { "Excerpt length must be between 80 and 2,000 characters" }
    }

    fun format(result: PassageSearchResult): String {
        if (result.passages.isEmpty()) {
            return "I could not find a matching passage in your imported documents. Try different words or select another document."
        }
        val first = result.passages.first()
        val excerpt = first.text.replace(WHITESPACE, " ").trim().take(maxExcerptCharacters)
        val location = when {
            first.locator.pageNumber != null -> "page ${first.locator.pageNumber}"
            first.locator.headingPath.isNotEmpty() -> first.locator.headingPath.joinToString(", ")
            else -> "passage ${first.ordinal + 1}"
        }
        return "I found ${result.passages.size} matching passages. The strongest match is in ${first.sourceDisplayName}, $location. The passage says: $excerpt"
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
    }
}
