package com.jarvis.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SpokenTextTest {
    @Test
    fun `markdown emphasis headings and bullets are removed`() {
        assertEquals("Hello there", SpokenText.clean("**Hello** _there_"))
        assertEquals("Plan", SpokenText.clean("## Plan"))
        assertEquals("first item second item", SpokenText.clean("- first item\n- second item"))
    }

    @Test
    fun `links keep their label and bare urls become the word link`() {
        assertEquals("the docs", SpokenText.clean("[the docs](https://example.com/a?b=c)"))
        assertEquals("see link now", SpokenText.clean("see https://example.com/long/path now"))
    }

    @Test
    fun `code is dropped or unwrapped and emoji are removed`() {
        assertEquals("Run it now", SpokenText.clean("Run it ```kotlin\nval x = 1\n``` now"))
        assertEquals("use gradlew", SpokenText.clean("use `gradlew`"))
        assertEquals("Done", SpokenText.clean("Done \uD83D\uDE80"))
    }

    @Test
    fun `plain text and numbers are left alone`() {
        assertEquals("Battery is at 64 percent and version 3.5 is out.", SpokenText.clean("Battery is at 64 percent and version 3.5 is out."))
        assertEquals("", SpokenText.clean("   "))
    }

    @Test
    fun `first sentence is released before the reply is complete`() {
        val stream = SpokenSentenceStream(minChunkChars = 10)
        assertEquals(emptyList(), stream.feed("Sure, I can help with"))
        assertEquals(listOf("Sure, I can help with that."), stream.feed("Sure, I can help with that. Let me"))
        assertEquals(listOf("Let me check your calendar."), stream.finish("Sure, I can help with that. Let me check your calendar."))
    }

    @Test
    fun `nothing is spoken twice across repeated feeds`() {
        val stream = SpokenSentenceStream(minChunkChars = 10)
        val spoken = mutableListOf<String>()
        val text = "Good evening. You have two meetings today. The first is at ten."
        for (end in text.indices) spoken += stream.feed(text.substring(0, end + 1))
        spoken += stream.finish(text)
        assertEquals(listOf("Good evening.", "You have two meetings today.", "The first is at ten."), spoken)
    }

    @Test
    fun `decimals and versions are not split into sentences`() {
        val stream = SpokenSentenceStream(minChunkChars = 5)
        assertEquals(emptyList(), stream.feed("The price is 3.5 dollars"))
        assertEquals(listOf("The price is 3.5 dollars today."), stream.finish("The price is 3.5 dollars today."))
    }

    @Test
    fun `short fragments are merged with the next sentence`() {
        val stream = SpokenSentenceStream(minChunkChars = 24)
        val result = stream.finish("Yes. I found the document you asked about earlier.")
        assertEquals(listOf("Yes. I found the document you asked about earlier."), result)
    }

    @Test
    fun `hindi sentence end is recognised`() {
        val stream = SpokenSentenceStream(minChunkChars = 5)
        assertEquals(listOf("आज दो मीटिंग हैं।"), stream.feed("आज दो मीटिंग हैं। अगली"))
    }

    @Test
    fun `line breaks end a sentence and unterminated text is released on finish`() {
        val stream = SpokenSentenceStream(minChunkChars = 5)
        assertEquals(listOf("First line here"), stream.feed("First line here\nSecond"))
        assertEquals(listOf("Second part without a full stop"), stream.finish("First line here\nSecond part without a full stop"))
    }

    @Test
    fun `replaced text restarts instead of being skipped`() {
        val stream = SpokenSentenceStream(minChunkChars = 5)
        assertEquals(listOf("A long first answer here."), stream.feed("A long first answer here. And"))
        val restarted = stream.finish("Hi there.")
        assertTrue(restarted.contains("Hi there."))
    }

    @Test
    fun `invalid chunk size is rejected`() {
        assertFailsWith<IllegalArgumentException> { SpokenSentenceStream(minChunkChars = 0) }
    }
}
