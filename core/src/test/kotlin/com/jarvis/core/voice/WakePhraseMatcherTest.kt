package com.jarvis.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class WakePhraseMatcherTest {
    private val matcher = WakePhraseMatcher()

    @Test
    fun `greeting plus name with no command wakes with an empty command`() {
        assertEquals(WakeMatch(""), matcher.match("Hey Jarvis"))
        assertEquals(WakeMatch(""), matcher.match("ok, Jarvis!"))
        assertEquals(WakeMatch(""), matcher.match("jarvis"))
    }

    @Test
    fun `words after the name become the command with original casing`() {
        assertEquals(WakeMatch("what time is it in London?"), matcher.match("Hey Jarvis, what time is it in London?"))
        assertEquals(WakeMatch("open my notes"), matcher.match("Jarvis — open my notes"))
    }

    @Test
    fun `common recogniser misspellings of the name are accepted`() {
        assertEquals(WakeMatch("hello"), matcher.match("hey jervis hello"))
        assertEquals(WakeMatch(""), matcher.match("Hi Jarvas."))
    }

    @Test
    fun `hindi and hinglish wake phrases are recognised`() {
        assertEquals(WakeMatch("aaj ka mausam kaisa hai"), matcher.match("suno jarvis aaj ka mausam kaisa hai"))
        assertEquals(WakeMatch("समय क्या है"), matcher.match("हे जार्विस, समय क्या है"))
        assertEquals(WakeMatch(""), matcher.match("जार्विस।"))
    }

    @Test
    fun `mentioning the name mid-sentence does not wake`() {
        assertNull(matcher.match("I watched a film about jarvis yesterday"))
        assertNull(matcher.match("tell jarvis to stop"))
        assertNull(matcher.match("hey there jarvis"))
    }

    @Test
    fun `similar but different words do not wake`() {
        assertNull(matcher.match("travis scott"))
        assertNull(matcher.match("hey jar"))
        assertNull(matcher.match(""))
        assertNull(matcher.match("   "))
        assertNull(matcher.match("hey hey"))
    }

    @Test
    fun `leading greeting count is bounded by configuration`() {
        assertEquals(WakeMatch(""), matcher.match("oh hey jarvis"))
        assertNull(matcher.match("hey hey hey jarvis"))
        val strict = WakePhraseMatcher(WakeWordSettings(maxLeadingWords = 0))
        assertNull(strict.match("hey jarvis"))
        assertEquals(WakeMatch("go"), strict.match("Jarvis go"))
    }

    @Test
    fun `first matching recogniser alternative wins`() {
        assertEquals(
            WakeMatch("play music"),
            matcher.match(listOf("hey service play music", "hey jarvis play music", "jarvis"))
        )
        assertNull(matcher.match(listOf("hello there", "travis")))
        assertNull(matcher.match(emptyList()))
    }

    @Test
    fun `custom assistant name is supported`() {
        val custom = WakePhraseMatcher(WakeWordSettings(assistantNames = listOf("friday")))
        assertEquals(WakeMatch("lights"), custom.match("Hey Friday lights"))
        assertNull(custom.match("hey jarvis lights"))
        assertEquals(WakeMatch(""), WakePhraseMatcher(WakeWordSettings(assistantNames = listOf("Friday"))).match("friday"))
    }

    @Test
    fun `error back-off doubles, is capped, and stops after the configured limit`() {
        val settings = WakeWordSettings(errorBackoffMillis = 1_000, maxErrorBackoffMillis = 3_000, maxConsecutiveErrors = 4)
        assertEquals(1_000, settings.delayAfterErrors(1))
        assertEquals(2_000, settings.delayAfterErrors(2))
        assertEquals(3_000, settings.delayAfterErrors(3))
        assertNull(settings.delayAfterErrors(4))
        assertFailsWith<IllegalArgumentException> { settings.delayAfterErrors(0) }
    }

    @Test
    fun `invalid settings are rejected`() {
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(assistantNames = emptyList()) }
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(assistantNames = listOf("jarvis!")) }
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(assistantNames = listOf("hey jarvis")) }
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(leadingWords = listOf("hey there")) }
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(maxLeadingWords = 5) }
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(errorBackoffMillis = 5_000, maxErrorBackoffMillis = 1_000) }
        assertFailsWith<IllegalArgumentException> { WakeWordSettings(handoffTimeoutMillis = 10) }
    }
}
