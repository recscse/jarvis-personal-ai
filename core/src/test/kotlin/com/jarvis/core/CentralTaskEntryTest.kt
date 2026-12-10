package com.jarvis.core

import com.jarvis.core.conversation.*
import com.jarvis.core.domain.*
import com.jarvis.core.execution.ExecutionJournal
import com.jarvis.core.orchestration.CentralTaskEntry
import com.jarvis.core.orchestration.CentralTaskEntryResult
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
