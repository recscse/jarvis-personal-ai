package com.jarvis.core.documents

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Deterministic, source-preserving chunker. Offsets are UTF-16 offsets into the original block,
 * matching Kotlin/JVM String indexing. It prefers paragraph/sentence/word boundaries and uses
 * bounded overlap so retrieval can recover context across adjacent chunks.
 */
class PassageChunker(
    private val maxCharacters: Int = 1_200,
    private val overlapCharacters: Int = 160
) {
    init {
        require(maxCharacters >= 100) { "maxCharacters must be at least 100" }
        require(overlapCharacters >= 0) { "overlapCharacters cannot be negative" }
        require(overlapCharacters < maxCharacters) { "Overlap must be smaller than chunk size" }
    }

    fun chunk(document: ExtractedDocument): List<PassageChunk> {
        val result = mutableListOf<PassageChunk>()
        document.blocks.forEach { block ->
            val ranges = splitRanges(block.text)
            ranges.forEach { (start, end) ->
                val passage = block.text.substring(start, end)
                val ordinal = result.size
                result += PassageChunk(
                    id = "${document.source.id.value}:$ordinal",
                    sourceId = document.source.id,
                    locator = block.locator,
                    ordinal = ordinal,
                    text = passage,
                    startOffset = start,
                    endOffsetExclusive = end,
                    textSha256 = sha256(passage)
                )
            }
        }
        return result
    }

    private fun splitRanges(text: String): List<Pair<Int, Int>> {
        val ranges = mutableListOf<Pair<Int, Int>>()
        var start = 0
        while (start < text.length) {
            while (start < text.length && text[start].isWhitespace()) start++
            if (start >= text.length) break

            val hardEnd = minOf(start + maxCharacters, text.length)
            var end = if (hardEnd == text.length) hardEnd else preferredBoundary(text, start, hardEnd)
            if (end <= start) end = hardEnd
            while (end > start && text[end - 1].isWhitespace()) end--
            if (end <= start) end = hardEnd
            ranges += start to end
            if (end == text.length) break

            val nextStart = (end - overlapCharacters).coerceAtLeast(start + 1)
            start = nextStart
        }
        return ranges
    }

    private fun preferredBoundary(text: String, start: Int, hardEnd: Int): Int {
        val minimumUsefulEnd = start + (maxCharacters * 2 / 3)
        for (index in hardEnd - 1 downTo minimumUsefulEnd) {
            if (text[index] == '\n' && index > 0 && text[index - 1] == '\n') return index + 1
        }
        for (index in hardEnd - 1 downTo minimumUsefulEnd) {
            if (text[index] == '.' || text[index] == '!' || text[index] == '?' || text[index] == ';') {
                if (index + 1 == text.length || text[index + 1].isWhitespace()) return index + 1
            }
        }
        for (index in hardEnd - 1 downTo minimumUsefulEnd) {
            if (text[index].isWhitespace()) return index
        }
        return hardEnd
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(StandardCharsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}
