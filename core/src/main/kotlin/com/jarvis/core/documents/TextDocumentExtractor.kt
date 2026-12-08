package com.jarvis.core.documents

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** Strict UTF-8 extraction for plain-text and Markdown sources. PDF extraction is a platform adapter. */
class TextDocumentExtractor {
    fun extract(source: DocumentSource, bytes: ByteArray): ExtractedDocument {
        require(source.mediaType == SupportedDocumentType.TEXT || source.mediaType == SupportedDocumentType.MARKDOWN) {
            "Text extraction only accepts TXT or Markdown sources"
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
        val blocks = if (source.mediaType == SupportedDocumentType.MARKDOWN) {
            extractMarkdownBlocks(decoded)
        } else {
            extractParagraphs(decoded, emptyList())
        }
        return ExtractedDocument(source, blocks)
    }

    private fun extractMarkdownBlocks(text: String): List<ExtractedBlock> {
        val headings = mutableListOf<String>()
        val result = mutableListOf<ExtractedBlock>()
        var paragraphStart = -1
        var paragraphEnd = -1
        var blockIndex = 0
        var inFence = false

        fun flushParagraph() {
            if (paragraphStart >= 0 && paragraphEnd > paragraphStart) {
                val raw = text.substring(paragraphStart, paragraphEnd)
                val leading = raw.indexOfFirst { !it.isWhitespace() }
                val trailing = raw.indexOfLast { !it.isWhitespace() }
                if (leading >= 0 && trailing >= leading) {
                    val start = paragraphStart + leading
                    val end = paragraphStart + trailing + 1
                    result += ExtractedBlock(
                        locator = SourceLocator(headingPath = headings.toList(), blockIndex = blockIndex++),
                        text = text.substring(start, end)
                    )
                }
            }
            paragraphStart = -1
            paragraphEnd = -1
        }

        var lineStart = 0
        while (lineStart <= text.length) {
            val newline = text.indexOf('\n', lineStart)
            val rawEnd = if (newline < 0) text.length else newline
            val lineEnd = if (rawEnd > lineStart && text[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd
            val line = text.substring(lineStart, lineEnd)
            val fenceLine = line.trimStart().startsWith("```") || line.trimStart().startsWith("~~~")

            if (!inFence) {
                val heading = HEADING.matchEntire(line)
                if (heading != null) {
                    flushParagraph()
                    val level = heading.groupValues[1].length
                    val title = heading.groupValues[2].trim()
                    while (headings.size >= level) headings.removeAt(headings.lastIndex)
                    headings += title
                    if (fenceLine) inFence = true
                } else if (line.isBlank()) {
                    flushParagraph()
                } else {
                    if (paragraphStart < 0) paragraphStart = lineStart
                    paragraphEnd = lineEnd
                    if (newline >= 0) paragraphEnd = newline
                    if (fenceLine) inFence = true
                }
            } else {
                if (paragraphStart < 0) paragraphStart = lineStart
                paragraphEnd = if (newline >= 0) newline else lineEnd
                if (fenceLine) inFence = false
            }

            if (newline < 0) break
            lineStart = newline + 1
        }
        flushParagraph()
        return result
    }

    private fun extractParagraphs(text: String, headingPath: List<String>): List<ExtractedBlock> {
        val blocks = mutableListOf<ExtractedBlock>()
        var blockStart = -1
        var blockEnd = -1
        var blockIndex = 0

        fun flush() {
            if (blockStart >= 0 && blockEnd > blockStart) {
                val raw = text.substring(blockStart, blockEnd)
                val leading = raw.indexOfFirst { !it.isWhitespace() }
                val trailing = raw.indexOfLast { !it.isWhitespace() }
                if (leading >= 0 && trailing >= leading) {
                    blocks += ExtractedBlock(
                        locator = SourceLocator(headingPath = headingPath, blockIndex = blockIndex++),
                        text = text.substring(blockStart + leading, blockStart + trailing + 1)
                    )
                }
            }
            blockStart = -1
            blockEnd = -1
        }

        var lineStart = 0
        while (lineStart <= text.length) {
            val newline = text.indexOf('\n', lineStart)
            val rawEnd = if (newline < 0) text.length else newline
            val lineEnd = if (rawEnd > lineStart && text[rawEnd - 1] == '\r') rawEnd - 1 else rawEnd
            val line = text.substring(lineStart, lineEnd)
            if (line.isBlank()) {
                flush()
            } else {
                if (blockStart < 0) blockStart = lineStart
                blockEnd = if (newline < 0) lineEnd else newline
            }
            if (newline < 0) break
            lineStart = newline + 1
        }
        flush()
        return blocks
    }

    private companion object {
        val HEADING = Regex("^(#{1,6})\\s+(.+?)\\s*#*\\s*$")
    }
}
