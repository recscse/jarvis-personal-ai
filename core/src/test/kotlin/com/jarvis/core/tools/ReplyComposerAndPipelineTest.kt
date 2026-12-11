package com.jarvis.core.tools

import com.jarvis.core.domain.*
import com.jarvis.core.execution.ActionExecutionPipeline
import com.jarvis.core.execution.ActionPipelineResult
import com.jarvis.core.execution.ExecutionJournal
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ReplyComposerAndPipelineTest {
    private val registry = JarvisToolCatalog.v1()
    private val composer = ReplyComposer()

    private fun execution(status: ExecutionStatus = ExecutionStatus.SUCCEEDED, output: Map<String, String> = emptyMap()) =
        ExecutionResult(ExecutionId("e1"), status, SideEffectState.NOT_STARTED, output)

    private fun verification(status: VerificationStatus) =
        VerificationResult(status, "post", emptyList(), emptySet(), "test")

    private fun reply(
        tool: String, output: Map<String, String>, verified: VerificationStatus = VerificationStatus.VERIFIED,
        status: ExecutionStatus = ExecutionStatus.SUCCEEDED, locked: Boolean = false
    ) = composer.compose(registry.find(tool)!!, execution(status, output), verification(verified), locked)

    @Test
    fun `verified results use the ok or reply-key template`() {
        assertEquals("Battery is at 64 percent.", reply("get_battery", mapOf("percent" to "64")))
        assertEquals(
            "Battery is at 64 percent and charging.",
            reply("get_battery", mapOf("percent" to "64", "reply_key" to "ok_charging"))
        )
        assertEquals("You have no alarm set.", reply("get_next_alarm", mapOf("reply_key" to "ok_none")))
        assertEquals("Battery is at 64 percent.", reply("get_battery", mapOf("percent" to "64", "reply_key" to "made_up")))
    }

    @Test
    fun `inconclusive results never claim success`() {
        assertEquals(
            "I've asked the clock app to set an alarm for 6:00 AM.",
            reply("set_alarm", mapOf("time" to "6:00 AM"), VerificationStatus.INCONCLUSIVE)
        )
        assertEquals("Opening WhatsApp.", reply("open_app", mapOf("app" to "WhatsApp"), VerificationStatus.INCONCLUSIVE))
        assertEquals(
            "I've asked your phone to do that, but I couldn't confirm it.",
            reply("get_battery", mapOf("percent" to "64"), VerificationStatus.INCONCLUSIVE)
        )
    }

    @Test
    fun `failures and missing values degrade to safe generic replies`() {
        assertEquals("Sorry, I couldn't do that.", reply("get_battery", mapOf("percent" to "64"), status = ExecutionStatus.FAILED))
        assertEquals("Sorry, I couldn't do that.", reply("get_battery", emptyMap(), VerificationStatus.NOT_VERIFIED))
        assertEquals("Done.", reply("get_battery", emptyMap()))
        assertEquals("Done.", reply("get_battery", mapOf("percent" to " ")))
    }

    @Test
    fun `personal tools reveal only the locked template while the phone is locked`() {
        val events = mapOf("count" to "2", "day" to "today", "first" to "Doctor at 10")
        assertEquals("You have 2 events today. First: Doctor at 10.", reply("get_today_events", events))
        assertEquals("You have 2 events today. Unlock your phone for details.", reply("get_today_events", events, locked = true))
        assertEquals("Battery is at 64 percent.", reply("get_battery", mapOf("percent" to "64"), locked = true))
    }

    @Test
    fun `clarify replies use the tool's question or a generic one`() {
        assertEquals("For what time?", composer.clarify(ToolCall.Clarify(registry.find("set_alarm")!!, "time")))
        val generic = ToolRegistry(listOf(registry.find("set_alarm")!!.copy(
            replyTemplates = mapOf("ok" to "Alarm set for {time}.")
        )))
        assertEquals(
            "I need one more detail: alarm time as HH:mm, 24-hour.",
            composer.clarify(ToolCall.Clarify(generic.find("set_alarm")!!, "time"))
        )
    }

    @Test
    fun `a parsed tool call runs through the existing action pipeline`() = runBlocking {
        val call = assertIs<ToolCall.Invoke>(
            assertIs<ToolCallParseResult.Accepted>(ToolCallParser(registry).parse("""{"tool":"get_battery"}""")).call
        )
        val journalEvents = mutableListOf<String>()
        val pipeline = ActionExecutionPipeline(
            registry = registry.asCapabilityRegistry(),
            policy = { _, _, digest -> AuthorizationDecision(AuthorizationStatus.ALLOW, digest, "test-v1", "read-only") },
            approvalGate = { _, _ -> false },
            executor = { proposal, _, _ ->
                assertEquals("get_battery", proposal.target)
                execution(output = mapOf("percent" to "71"))
            },
            verifier = { proposal, result ->
                VerificationResult(
                    if (result.output["percent"]?.toIntOrNull() in 0..100) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                    proposal.expectedPostcondition, listOf("percent in range"), emptySet(), "range check"
                )
            },
            journal = object : ExecutionJournal {
                override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) { journalEvents += "running" }
                override suspend fun recordResult(
                    proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String, result: ExecutionResult
                ) { journalEvents += "recorded" }
            }
        )
        val proposal = call.toActionProposal(TaskId("t1"), "plan-1", StepId("s1"), "user asked for battery")
        assertEquals(call.spec.postcondition, proposal.expectedPostcondition)
        val finished = assertIs<ActionPipelineResult.Finished>(pipeline.run(proposal))
        assertEquals(listOf("running", "recorded"), journalEvents)
        assertEquals(VerificationStatus.VERIFIED, finished.verification.status)
        assertEquals("Battery is at 71 percent.", composer.compose(call.spec, finished.execution, finished.verification, false))
    }

    @Test
    fun `undeclared arguments are still rejected by the pipeline`() = runBlocking {
        val spec = registry.find("get_battery")!!
        val forged = ToolCall.Invoke(spec, mapOf("extra" to "1"))
            .toActionProposal(TaskId("t1"), "plan-1", StepId("s1"), "forged")
        val pipeline = ActionExecutionPipeline(
            registry = registry.asCapabilityRegistry(),
            policy = { _, _, digest -> AuthorizationDecision(AuthorizationStatus.ALLOW, digest, "test-v1", "x") },
            approvalGate = { _, _ -> false },
            executor = { _, _, _ -> error("must not execute") },
            verifier = { _, _ -> error("must not verify") },
            journal = object : ExecutionJournal {
                override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) = error("must not journal")
                override suspend fun recordResult(
                    proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String, result: ExecutionResult
                ) = error("must not journal")
            }
        )
        assertIs<ActionPipelineResult.Rejected>(pipeline.run(forged))
        Unit
    }
}
