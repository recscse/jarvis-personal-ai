package com.jarvis.core.messages

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MessageSpeechTest {
    private val now = 10_000_000_000L

    @Test
    fun `ages are plain words`() {
        assertEquals("just now", MessageSpeech.ago(now, now - 20_000))
        assertEquals("a minute ago", MessageSpeech.ago(now, now - 70_000))
        assertEquals("5 minutes ago", MessageSpeech.ago(now, now - 5 * 60_000))
        assertEquals("an hour ago", MessageSpeech.ago(now, now - 75 * 60_000))
        assertEquals("3 hours ago", MessageSpeech.ago(now, now - 3 * 3_600_000))
        assertEquals("yesterday", MessageSpeech.ago(now, now - 30 * 3_600_000))
        assertEquals("3 days ago", MessageSpeech.ago(now, now - 3 * 86_400_000))
    }

    @Test
    fun `senders are read sensibly`() {
        assertEquals("Mom", MessageSpeech.sender("Mom"))
        assertEquals("H D F C B K", MessageSpeech.sender("VM-HDFCBK"))
        assertEquals("9 8 1 2 3 4 5 6 7 8", MessageSpeech.sender("+919812345678").takeLast(19))
        assertEquals("an unknown sender", MessageSpeech.sender("  "))
    }

    @Test
    fun `a summary counts reads the first few and points to the rest`() {
        val messages = (1..5).map { InboundMessage("Friend $it", "Hello number $it", now - it * 60_000L) }
        val text = MessageSpeech.summary(messages, now, limit = 3)
        assertTrue(text.startsWith("You have 5 messages."), text)
        assertTrue("First, from Friend 1: Hello number 1" in text, text)
        assertTrue("Next, from Friend 3" in text, text)
        assertTrue("Friend 4" !in text, text)
        assertTrue(text.endsWith("There are 2 more on your screen."), text)
        assertEquals("", MessageSpeech.summary(emptyList(), now))
    }

    @Test
    fun `long bodies are trimmed and links are not read out`() {
        val body = "Check https://example.com/very/long/link " + "word ".repeat(100)
        val line = MessageSpeech.oneLine(InboundMessage("Shop", body, now))
        assertTrue(line.length <= "From Shop: ".length + MessageSpeech.MAX_BODY_CHARS, line.length.toString())
        assertTrue("https" !in line, line)
    }
}
