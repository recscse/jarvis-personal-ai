package com.jarvis.core

import com.jarvis.core.conversation.*
import com.jarvis.core.domain.*
import com.jarvis.core.execution.ExecutionJournal
import com.jarvis.core.orchestration.CentralTaskEntry
import com.jarvis.core.orchestration.CentralTaskEntryResult
import com.jarvis.core.orchestration.ToolBinding
import com.jarvis.core.orchestration.ToolPreparation
import com.jarvis.core.routing.DefaultToolRules
import com.jarvis.core.execution.CapabilityExecutor
import com.jarvis.core.execution.PostconditionVerifier
import com.jarvis.core.routing.RuleRouter
import com.jarvis.core.routing.TurnRouter
import com.jarvis.core.tools.JarvisToolCatalog
import com.jarvis.core.ports.TaskRepository
import java.time.Instant
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CentralTaskEntryTest {
    @Test
    fun persistsAndVerifiesTheSameTaskForAConversationTurn() = runSuspend {
        val repository = InMemoryTaskRepository()
        val journal = InMemoryExecutionJournal(repository)
        val entry = CentralTaskEntry(
            repository = repository,
            journal = journal,
            conversation = conversation(answer = "The answer is 42."),
            now = { Instant.EPOCH },
            newId = sequenceIds()
        )

        val result = entry.submit("  What is the answer?  ")

        val completed = assertIs<CentralTaskEntryResult.Completed>(result)
        assertEquals("The answer is 42.", completed.answer)
        assertEquals(listOf("selected.pdf" to "page 2"), completed.evidence.map { it.sourceName to it.location })
        assertEquals(TaskStatus.COMPLETED_VERIFIED, repository.find(completed.taskId)?.status)
        val plan = repository.loadLatestPlan(completed.taskId)!!
        assertEquals(StepStatus.VERIFIED, plan.steps.single().status)
        assertEquals(1, journal.dispatchCount)
        assertEquals(1, journal.resultCount)
        assertEquals(VerificationStatus.VERIFIED, completed.verification.status)
        assertTrue(completed.verification.explanation.contains("factual accuracy"))
    }

    @Test
    fun failedLocalGenerationDoesNotProduceACompletedTask() = runSuspend {
        val repository = InMemoryTaskRepository()
        val journal = InMemoryExecutionJournal(repository)
        val model = object : ConversationalModelGateway {
            override suspend fun generate(prompt: String, onPartial: (String) -> Unit): String {
                error("model unavailable")
            }
            override suspend fun resetConversation() = Unit
        }
        val entry = CentralTaskEntry(
            repository = repository,
            journal = journal,
            conversation = ConversationOrchestrator(model, ConversationEvidenceRetriever { emptyList() }),
            now = { Instant.EPOCH },
            newId = sequenceIds()
        )

        val result = entry.submit("Explain this")

        val failed = assertIs<CentralTaskEntryResult.NotCompleted>(result)
        assertIs<com.jarvis.core.orchestration.TaskRunResult.Failed>(failed.result)
        assertEquals(TaskStatus.FAILED, repository.find(failed.taskId)?.status)
        assertEquals(StepStatus.FAILED, repository.loadLatestPlan(failed.taskId)?.steps?.single()?.status)
        assertEquals(1, journal.dispatchCount)
        assertEquals(1, journal.resultCount)
    }

    @Test
    fun rejectsBlankMessagesBeforeCreatingDurableTasks() = runSuspend {
        val repository = InMemoryTaskRepository()
        val entry = CentralTaskEntry(
            repository = repository,
            journal = InMemoryExecutionJournal(repository),
            conversation = conversation("unused"),
            now = { Instant.EPOCH },
            newId = sequenceIds()
        )

        val failure = runCatching { entry.submit("   ") }.exceptionOrNull()

        assertIs<IllegalArgumentException>(failure)
        assertEquals(0, repository.taskCount)
    }

    @Test
    fun phoneToolTurnIsDurableVerifiedAndAnsweredWithoutTheModel() = runSuspend {
        val repository = InMemoryTaskRepository()
        val journal = InMemoryExecutionJournal(repository)
        val entry = toolEntry(repository, journal, batteryBinding(percent = "64"), conversation = failingConversation())

        assertTrue(entry.routesToTool("battery kitni hai"))
        val completed = assertIs<CentralTaskEntryResult.Completed>(entry.submit("battery kitni hai"))

        assertEquals("Battery is at 64 percent.", completed.answer)
        assertEquals("get_battery", completed.toolName)
        assertEquals(TaskStatus.COMPLETED_VERIFIED, repository.find(completed.taskId)?.status)
        val step = repository.loadLatestPlan(completed.taskId)!!.steps.single()
        assertEquals(StepType.INVOKE_TOOL, step.type)
        assertEquals(StepStatus.VERIFIED, step.status)
        assertEquals(1, journal.dispatchCount)
        assertEquals(1, journal.resultCount)
    }

    @Test
    fun unverifiedToolResultIsNotReportedAsSuccess() = runSuspend {
        val repository = InMemoryTaskRepository()
        val entry = toolEntry(repository, InMemoryExecutionJournal(repository), batteryBinding(percent = "640"))

        val result = assertIs<CentralTaskEntryResult.NotCompleted>(entry.submit("what's my battery"))

        assertEquals("Sorry, I couldn't do that.", result.message)
        assertEquals("get_battery", result.toolName)
        assertTrue(repository.find(result.taskId)?.status != TaskStatus.COMPLETED_VERIFIED)
    }

    @Test
    fun toolExceptionsBecomeFailedTurnsNotCrashes() = runSuspend {
        val repository = InMemoryTaskRepository()
        val binding = ToolBinding(
            spec = JarvisToolCatalog.v1().find("get_battery")!!,
            executor = CapabilityExecutor { _, _, _ -> throw IllegalStateException("battery service down") },
            verifier = PostconditionVerifier { _, _ -> error("must not verify a failed execution") }
        )
        val entry = toolEntry(repository, InMemoryExecutionJournal(repository), binding)

        val result = assertIs<CentralTaskEntryResult.NotCompleted>(entry.submit("battery"))
        assertEquals("Sorry, I couldn't do that.", result.message)
    }

    @Test
    fun missingPermissionStopsBeforeAnyTaskIsCreated() = runSuspend {
        val repository = InMemoryTaskRepository()
        val journal = InMemoryExecutionJournal(repository)
        val binding = ToolBinding(
            spec = JarvisToolCatalog.v1().find("get_today_events")!!,
            executor = CapabilityExecutor { _, _, _ -> error("must not execute") },
            verifier = PostconditionVerifier { _, _ -> error("must not verify") },
            missingPermissions = { setOf("android.permission.READ_CALENDAR") }
        )
        val entry = toolEntry(repository, journal, binding)

        val result = assertIs<CentralTaskEntryResult.PermissionRequired>(entry.submit("what's on my calendar today"))
        assertEquals(setOf("android.permission.READ_CALENDAR"), result.permissions)
        assertEquals(0, journal.dispatchCount)
    }

    @Test
    fun personalToolResultsAreRedactedWhileLocked() = runSuspend {
        val repository = InMemoryTaskRepository()
        val binding = ToolBinding(
            spec = JarvisToolCatalog.v1().find("get_today_events")!!,
            executor = CapabilityExecutor { proposal, _, _ ->
                ExecutionResult(
                    ExecutionId("x"), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED,
                    mapOf("count" to "2", "day" to proposal.arguments.getValue("day"), "first" to "Doctor at 10")
                )
            },
            verifier = PostconditionVerifier { proposal, _ ->
                VerificationResult(VerificationStatus.VERIFIED, proposal.expectedPostcondition, listOf("query ok"), emptySet(), "ok")
            }
        )
        val entry = CentralTaskEntry(
            repository = repository, journal = InMemoryExecutionJournal(repository), conversation = failingConversation(),
            now = { Instant.EPOCH }, newId = sequenceIds(),
            toolRouter = TurnRouter(listOf(RuleRouter(JarvisToolCatalog.v1()))), toolBindings = listOf(binding),
            isDeviceLocked = { true }
        )

        val completed = assertIs<CentralTaskEntryResult.Completed>(entry.submit("kal ka schedule kya hai"))
        assertEquals("You have 2 events tomorrow. Unlock your phone for details.", completed.answer)
    }

    @Test
    fun unboundToolsAndOrdinaryQuestionsStillReachTheConversationModel() = runSuspend {
        val repository = InMemoryTaskRepository()
        val entry = toolEntry(repository, InMemoryExecutionJournal(repository), batteryBinding("50"), conversation("Model reply."))

        assertTrue(!entry.routesToTool("what's the time"))
        val timeTurn = assertIs<CentralTaskEntryResult.Completed>(entry.submit("what's the time"))
        assertEquals("Model reply.", timeTurn.answer)
        assertEquals(null, timeTurn.toolName)
        val chat = assertIs<CentralTaskEntryResult.Completed>(entry.submit("how does a battery work?"))
        assertEquals("Model reply.", chat.answer)
    }

    @Test
    fun clarificationAnswerCompletesTheAlarm() = runSuspend {
        val repository = InMemoryTaskRepository()
        val journal = InMemoryExecutionJournal(repository)
        val alarms = mutableListOf<String>()
        val entry = controlEntry(repository, journal, alarmBinding(alarms, verified = true))

        val question = assertIs<CentralTaskEntryResult.Clarification>(entry.submit("alarm lagao"))
        assertEquals("For what time?", question.question)
        assertEquals(0, journal.dispatchCount)
        assertTrue(entry.routesToTool("subah 6 baje"))

        val done = assertIs<CentralTaskEntryResult.Completed>(entry.submit("subah 6 baje"))
        assertEquals("Alarm set for 06:00.", done.answer)
        assertEquals(listOf("06:00"), alarms)
        assertEquals(1, journal.dispatchCount)
    }

    @Test
    fun clarificationCanBeCancelledOrReplacedAndExpires() = runSuspend {
        val repository = InMemoryTaskRepository()
        var clock = Instant.parse("2026-12-11T09:30:00Z")
        val alarms = mutableListOf<String>()
        val entry = controlEntry(repository, InMemoryExecutionJournal(repository), alarmBinding(alarms, verified = true), now = { clock })

        assertIs<CentralTaskEntryResult.Clarification>(entry.submit("set an alarm"))
        assertEquals("Okay, I've cancelled that.", assertIs<CentralTaskEntryResult.Declined>(entry.submit("rehne do")).message)

        assertIs<CentralTaskEntryResult.Clarification>(entry.submit("set an alarm"))
        clock = clock.plusSeconds(600)
        assertTrue(!entry.routesToTool("6 am"))
        assertIs<CentralTaskEntryResult.NotCompleted>(entry.submit("6 am"))  // expired → conversation (model unavailable)
        assertEquals(emptyList(), alarms)

        assertIs<CentralTaskEntryResult.Clarification>(entry.submit("set an alarm"))
        assertIs<CentralTaskEntryResult.NotCompleted>(entry.submit("tell me a joke"))  // not an answer → conversation
        assertIs<CentralTaskEntryResult.NotCompleted>(entry.submit("7 am"))  // pending was cleared
        assertEquals(emptyList(), alarms)
    }

    @Test
    fun unconfirmableActionIsReportedAsRequestedNotSuccess() = runSuspend {
        val repository = InMemoryTaskRepository()
        val alarms = mutableListOf<String>()
        val entry = controlEntry(repository, InMemoryExecutionJournal(repository), alarmBinding(alarms, verified = false))

        val requested = assertIs<CentralTaskEntryResult.Requested>(entry.submit("set an alarm for 6 am"))
        assertEquals("I've asked the clock app to set an alarm for 06:00.", requested.message)
        assertTrue(repository.find(requested.taskId)?.status != TaskStatus.COMPLETED_VERIFIED)
        assertEquals(StepStatus.OUTCOME_UNKNOWN, repository.loadLatestPlan(requested.taskId)!!.steps.single().status)
    }

    @Test
    fun executorThatCannotConfirmDispatchIsAlsoRequested() = runSuspend {
        val repository = InMemoryTaskRepository()
        val binding = ToolBinding(
            spec = JarvisToolCatalog.v1().find("open_app")!!,
            executor = CapabilityExecutor { proposal, _, _ ->
                ExecutionResult(ExecutionId("x"), ExecutionStatus.SUCCEEDED, SideEffectState.UNKNOWN, mapOf("app" to proposal.arguments.getValue("app")))
            },
            verifier = PostconditionVerifier { _, _ -> error("pipeline must not verify an unconfirmed side effect") },
            prepare = { call -> ToolPreparation.Ready(call.copy(arguments = mapOf("app" to "WhatsApp"))) }
        )
        val entry = controlEntry(repository, InMemoryExecutionJournal(repository), binding)

        assertEquals("Opening WhatsApp.", assertIs<CentralTaskEntryResult.Requested>(entry.submit("whatsapp kholo")).message)
    }

    @Test
    fun preparationCanDeclineOrAskBeforeAnyTaskExists() = runSuspend {
        val repository = InMemoryTaskRepository()
        val journal = InMemoryExecutionJournal(repository)
        val launched = mutableListOf<String>()
        val binding = ToolBinding(
            spec = JarvisToolCatalog.v1().find("open_app")!!,
            executor = CapabilityExecutor { proposal, _, _ ->
                launched += proposal.arguments.getValue("app")
                ExecutionResult(ExecutionId("x"), ExecutionStatus.SUCCEEDED, SideEffectState.CONFIRMED, proposal.arguments)
            },
            verifier = PostconditionVerifier { proposal, _ ->
                VerificationResult(VerificationStatus.INCONCLUSIVE, proposal.expectedPostcondition, emptyList(), emptySet(), "no read-back")
            },
            prepare = { call ->
                when (call.arguments.getValue("app").lowercase()) {
                    "door" -> ToolPreparation.Decline("I couldn't find an app called door.")
                    "you" -> ToolPreparation.Clarify("app", "Which one: YouTube or YouTube Music?")
                    else -> ToolPreparation.Ready(call.copy(arguments = mapOf("app" to "YouTube Music")))
                }
            }
        )
        val entry = controlEntry(repository, journal, binding)

        assertEquals("I couldn't find an app called door.", assertIs<CentralTaskEntryResult.Declined>(entry.submit("open door")).message)
        assertEquals(0, journal.dispatchCount)
        assertEquals("Which one: YouTube or YouTube Music?", assertIs<CentralTaskEntryResult.Clarification>(entry.submit("open you")).question)
        assertEquals("Opening YouTube Music.", assertIs<CentralTaskEntryResult.Requested>(entry.submit("YouTube Music")).message)
        assertEquals(listOf("YouTube Music"), launched)
    }

    @Test
    fun failedToolUsesItsSpecificExplanation() = runSuspend {
        val repository = InMemoryTaskRepository()
        val binding = ToolBinding(
            spec = JarvisToolCatalog.v1().find("torch")!!,
            executor = CapabilityExecutor { _, _, _ ->
                ExecutionResult(ExecutionId("x"), ExecutionStatus.FAILED, SideEffectState.NOT_STARTED, mapOf("reply_key" to "no_torch"), "NO_TORCH")
            },
            verifier = PostconditionVerifier { _, _ -> error("must not verify") }
        )
        val entry = controlEntry(repository, InMemoryExecutionJournal(repository), binding)

        assertEquals(
            "This phone doesn't have a torch I can control.",
            assertIs<CentralTaskEntryResult.NotCompleted>(entry.submit("torch jalao")).message
        )
    }

    // --- P6: adopted micro-model stage ----------------------------------------------------------------------------

    private fun confident(text: String) = com.jarvis.core.micro.MicroGeneration(text, com.jarvis.core.micro.MicroGeneration.Status.COMPLETE, 0.99, 0.9, text.length)

    private fun specialistEntry(conversation: ConversationOrchestrator, generate: (String) -> com.jarvis.core.micro.MicroGeneration): Pair<CentralTaskEntry, InMemoryTaskRepository> {
        val repository = InMemoryTaskRepository()
        val binding = batteryBinding("64")
        val callable = JarvisToolCatalog.v1().only(setOf(binding.spec.modelName))
        val micro = com.jarvis.core.micro.MicroRouter(
            listOf(com.jarvis.core.micro.MicroSpecialist("phone-info", com.jarvis.core.tools.ToolDomain.PHONE_INFO, generate)), callable
        )
        val entry = CentralTaskEntry(
            repository = repository,
            journal = InMemoryExecutionJournal(repository),
            conversation = conversation,
            now = { Instant.EPOCH },
            newId = sequenceIds(),
            toolRouter = TurnRouter(listOf(RuleRouter(callable))),
            toolBindings = listOf(binding),
            specialistRouter = { micro },
            specialistDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
        return entry to repository
    }

    @Test
    fun `adopted specialist handles a phrasing the rules miss, with one inference for preview and turn`() {
        var calls = 0
        val (entry, _) = specialistEntry(failingConversation()) { calls++; confident("""{"tool":"get_battery","args":{}}""") }
        val phrase = "phone ka juice kitna bacha"
        assertEquals(false, entry.routesToTool(phrase), "rules-only check must not run the model")
        assertEquals(0, calls)
        assertTrue(runSuspend { entry.routesToToolIncludingSpecialists(phrase) })
        val result = assertIs<CentralTaskEntryResult.Completed>(runSuspend { entry.submit(phrase) })
        assertEquals("get_battery", result.toolName)
        assertEquals(1, calls)
    }

    @Test
    fun `rules take precedence over specialists`() {
        var calls = 0
        val (entry, _) = specialistEntry(failingConversation()) { calls++; confident("""{"route":"qwen"}""") }
        assertEquals("get_battery", assertIs<CentralTaskEntryResult.Completed>(runSuspend { entry.submit("battery kitni hai") }).toolName)
        assertEquals(0, calls)
    }

    @Test
    fun `unconfident or other-domain specialist output goes to conversation`() {
        val outputs = ArrayDeque(listOf(
            com.jarvis.core.micro.MicroGeneration("""{"tool":"get_battery","args":{}}""", com.jarvis.core.micro.MicroGeneration.Status.COMPLETE, 0.6, 0.5, 5),
            confident("""{"tool":"open_app","args":{"app":"youtube"}}"""),
        ))
        val (entry, _) = specialistEntry(conversation("Here is an answer.")) { outputs.removeFirst() }
        assertEquals(null, assertIs<CentralTaskEntryResult.Completed>(runSuspend { entry.submit("tell me something nice") }).toolName)
        assertEquals(null, assertIs<CentralTaskEntryResult.Completed>(runSuspend { entry.submit("something else entirely") }).toolName)
    }

    private fun controlEntry(
        repository: InMemoryTaskRepository,
        journal: InMemoryExecutionJournal,
        binding: ToolBinding,
        now: () -> Instant = { Instant.parse("2026-12-11T09:30:00Z") }
    ) = CentralTaskEntry(
        repository = repository,
        journal = journal,
        conversation = failingConversation(),
        now = now,
        newId = sequenceIds(),
        toolRouter = TurnRouter(listOf(RuleRouter(
            JarvisToolCatalog.v1().only(setOf(binding.spec.modelName)),
            DefaultToolRules.v1 { java.time.LocalTime.of(15, 0) }
        ))),
        toolBindings = listOf(binding),
        zone = { java.time.ZoneOffset.UTC }
    )

    private fun alarmBinding(alarms: MutableList<String>, verified: Boolean) = ToolBinding(
        spec = JarvisToolCatalog.v1().find("set_alarm")!!,
        executor = CapabilityExecutor { proposal, _, _ ->
            alarms += proposal.arguments.getValue("time")
            ExecutionResult(ExecutionId("alarm"), ExecutionStatus.SUCCEEDED, SideEffectState.CONFIRMED, mapOf("time" to proposal.arguments.getValue("time")))
        },
        verifier = PostconditionVerifier { proposal, _ ->
            VerificationResult(
                if (verified) VerificationStatus.VERIFIED else VerificationStatus.INCONCLUSIVE,
                proposal.expectedPostcondition, emptyList(), emptySet(), "next alarm read-back"
            )
        }
    )

    private fun toolEntry(
        repository: InMemoryTaskRepository,
        journal: InMemoryExecutionJournal,
        binding: ToolBinding,
        conversation: ConversationOrchestrator = failingConversation()
    ) = CentralTaskEntry(
        repository = repository,
        journal = journal,
        conversation = conversation,
        now = { Instant.EPOCH },
        newId = sequenceIds(),
        toolRouter = TurnRouter(listOf(RuleRouter(JarvisToolCatalog.v1().only(setOf(binding.spec.modelName))))),
        toolBindings = listOf(binding)
    )

    private fun batteryBinding(percent: String) = ToolBinding(
        spec = JarvisToolCatalog.v1().find("get_battery")!!,
        executor = CapabilityExecutor { _, _, _ ->
            ExecutionResult(ExecutionId("battery"), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED, mapOf("percent" to percent))
        },
        verifier = PostconditionVerifier { proposal, result ->
            val ok = result.output["percent"]?.toIntOrNull() in 0..100
            VerificationResult(
                if (ok) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                proposal.expectedPostcondition, emptyList(), emptySet(), "range check"
            )
        }
    )

    private fun failingConversation() = ConversationOrchestrator(
        object : ConversationalModelGateway {
            override suspend fun generate(prompt: String, onPartial: (String) -> Unit): String = error("no model loaded")
            override suspend fun resetConversation() = Unit
        },
        ConversationEvidenceRetriever { emptyList() }
    )

    private fun conversation(answer: String): ConversationOrchestrator {
        val model = object : ConversationalModelGateway {
            override suspend fun generate(prompt: String, onPartial: (String) -> Unit): String {
                onPartial(answer)
                return answer
            }
            override suspend fun resetConversation() = Unit
        }
        return ConversationOrchestrator(
            model = model,
            evidenceRetriever = ConversationEvidenceRetriever {
                listOf(ConversationEvidence("selected.pdf", "page 2", "Relevant verified passage."))
            }
        )
    }

    private fun sequenceIds(): () -> String {
        var next = 0
        return { "test-id-${++next}" }
    }

    private class InMemoryTaskRepository : TaskRepository {
        private val tasks = linkedMapOf<TaskId, Task>()
        private val plans = linkedMapOf<String, Plan>()
        val taskCount: Int get() = tasks.size

        override suspend fun create(task: Task): Task {
            check(tasks.putIfAbsent(task.id, task) == null)
            return task
        }
        override suspend fun find(taskId: TaskId): Task? = tasks[taskId]
        override suspend fun savePlan(plan: Plan) { plans[plan.id] = plan }
        override suspend fun loadPlan(planId: String): Plan? = plans[planId]
        override suspend fun loadLatestPlan(taskId: TaskId): Plan? =
            plans.values.filter { it.taskId == taskId }.maxByOrNull { it.version }

        override suspend fun transition(taskId: TaskId, expected: TaskStatus, next: TaskStatus) {
            val current = tasks[taskId] ?: error("Task not found")
            check(current.status == expected)
            tasks[taskId] = current.copy(status = next)
        }

        override suspend fun transitionStep(planId: String, stepId: StepId, expected: StepStatus, next: StepStatus) {
            val plan = plans[planId] ?: error("Plan not found")
            plans[planId] = plan.copy(steps = plan.steps.map { step ->
                if (step.id != stepId) step else {
                    check(step.status == expected)
                    step.copy(status = next)
                }
            })
        }
    }

    private class InMemoryExecutionJournal(private val repository: InMemoryTaskRepository) : ExecutionJournal {
        var dispatchCount = 0
            private set
        var resultCount = 0
            private set

        override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) {
            dispatchCount++
            repository.transitionStep(proposal.planId, proposal.stepId, StepStatus.READY, StepStatus.RUNNING)
        }

        override suspend fun recordResult(
            proposal: ActionProposal,
            manifest: CapabilityManifest,
            actionDigest: String,
            result: ExecutionResult
        ) {
            resultCount++
            val next = when (result.status) {
                ExecutionStatus.SUCCEEDED -> StepStatus.SUCCEEDED_UNVERIFIED
                ExecutionStatus.FAILED, ExecutionStatus.REJECTED -> StepStatus.FAILED
                ExecutionStatus.TIMED_OUT -> StepStatus.OUTCOME_UNKNOWN
            }
            repository.transitionStep(proposal.planId, proposal.stepId, StepStatus.RUNNING, next)
        }
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var value: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { value = result }
        })
        return checkNotNull(value).getOrThrow()
    }
}
