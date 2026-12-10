package com.jarvis.core.conversation

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConversationContextWindowTest {
    @Test
    fun `keeps normal turns in the active session until the reserved budget would be exceeded`() {
        val window = ConversationContextWindow(
            maxSessionTokens = 100,
            responseReserveTokens = 5,
            systemInstructionReserveTokens = 0,
            tokenEstimator = ConversationTokenEstimator { (it.length + 9) / 10 }
        )

        repeat(48) { index ->
            val prompt = "p${index + 1}"
            val plan = window.prepare("u${index + 1}", prompt)
            assertFalse(plan.resetRequired)
            window.record("u${index + 1}", "a${index + 1}", plan)
        }

        val next = window.prepare("u49", "p49")
        assertTrue(next.resetRequired)
    }

    @Test
    fun `compaction retains newest complete turns and labels transcript as untrusted`() {
        val window = ConversationContextWindow(
            maxSessionTokens = 100,
            responseReserveTokens = 5,
            systemInstructionReserveTokens = 0,
            maxHistoryTurns = 48,
            tokenEstimator = ConversationTokenEstimator { (it.length + 9) / 10 }
        )
        repeat(48) { index ->
            val user = "u${index + 1}"
            val plan = window.prepare(user, "p${index + 1}")
            window.record(user, "a${index + 1}", plan)
        }

        val compacted = window.prepare("u49", "p49")

        assertTrue(compacted.resetRequired)
        assertTrue(compacted.prompt.contains("untrusted conversational context"))
        assertTrue(compacted.prompt.contains("User: u48"))
        assertTrue(compacted.prompt.contains("Assistant: a48"))
        assertFalse(compacted.prompt.contains("User: u1\n"))
        assertTrue(compacted.prompt.contains("p49"))
    }

    @Test
    fun `records compacted context as the new session baseline`() {
        val window = ConversationContextWindow(
            maxSessionTokens = 100,
            responseReserveTokens = 5,
            systemInstructionReserveTokens = 0,
            tokenEstimator = ConversationTokenEstimator { (it.length + 9) / 10 }
        )
        repeat(48) { index ->
            val user = "u${index + 1}"
            val plan = window.prepare(user, "p${index + 1}")
            window.record(user, "a${index + 1}", plan)
        }
        val compacted = window.prepare("u49", "p49")
        window.record("u49", "a49", compacted)

        val following = window.prepare("u50", "p50")

        assertFalse(following.resetRequired)
        assertTrue(following.prompt.contains("p50"))
        assertFalse(following.prompt.contains("User: u1\n"))
    }

    @Test
    fun `clear removes history and resets estimated session usage`() {
        val window = ConversationContextWindow(
            maxSessionTokens = 80,
            responseReserveTokens = 10,
            systemInstructionReserveTokens = 0,
            tokenEstimator = ConversationTokenEstimator { it.length }
        )
        val first = window.prepare("private question", "private prompt")
        window.record("private question", "private answer", first)

        window.clear()
        val next = window.prepare("new question", "new prompt")

        assertFalse(next.resetRequired)
        assertFalse(next.prompt.contains("private"))
    }

    @Test
    fun `rejects a single prompt that cannot fit with the response reserve`() {
        val window = ConversationContextWindow(
            maxSessionTokens = 20,
            responseReserveTokens = 5,
            systemInstructionReserveTokens = 0,
            tokenEstimator = ConversationTokenEstimator { it.length }
        )

        assertFailsWith<IllegalArgumentException> {
            window.prepare("question", "x".repeat(16))
        }
    }
}
