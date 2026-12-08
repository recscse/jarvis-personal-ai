package com.jarvis.core

import com.jarvis.core.domain.*
import com.jarvis.core.execution.*
import com.jarvis.core.orchestration.*
import com.jarvis.core.ports.TaskRepository
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PipelineStepRunnerTest {
    @Test fun journalsBeforeDispatchAndMarksVerifiedOnlyAfterPostconditionCheck() = runSuspend {
        val repository = MemoryRepository()
        val task = task()
        val plan = plan(task.id)
        repository.create(task)
        repository.savePlan(plan)
        repository.transitionStep(plan.id, StepId("read"), StepStatus.PENDING, StepStatus.READY)
        val manifest = manifest()
        val pipeline = ActionExecutionPipeline(
            registry = CapabilityRegistry { manifest },
            policy = ActionPolicy { _, _, digest -> AuthorizationDecision(AuthorizationStatus.ALLOW, digest, "p1", "allowed") },
            approvalGate = ApprovalGate { _, _ -> false },
            executor = CapabilityExecutor { _, _, _ -> ExecutionResult(ExecutionId("exec"), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED) },
            verifier = PostconditionVerifier { action, _ -> VerificationResult(VerificationStatus.VERIFIED, action.expectedPostcondition, listOf("read confirmed"), emptySet(), "verified") },
            journal = object : ExecutionJournal {
                override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) {
                    repository.transitionStep(plan.id, proposal.stepId, StepStatus.READY, StepStatus.RUNNING)
                }
                override suspend fun recordResult(proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String, result: ExecutionResult) {
                    repository.transitionStep(plan.id, proposal.stepId, StepStatus.RUNNING, StepStatus.SUCCEEDED_UNVERIFIED)
                }
            }
        )
        val runner = PipelineStepRunner(
            repository,
            ActionProposalFactory { t, p, s -> ActionProposal(t.id, p.id, s.id, manifest.id, 1, "selected-doc", mapOf("uri" to "content://selected"), "read", s.expectedPostcondition) },
            pipeline,
            StepReconciler { _, _, _ -> error("Fresh READY step must not invoke recovery") }
        )

        val result = runner.run(task, plan.copy(steps = listOf(plan.steps.single().copy(status = StepStatus.READY))), plan.steps.single().copy(status = StepStatus.READY))
        assertIs<StepRunResult.Verified>(result)
        assertEquals(StepStatus.VERIFIED, repository.loadPlan(plan.id)?.steps?.single()?.status)
    }

    @Test fun awaitingApprovalDoesNotMarkStepRunning() = runSuspend {
        val repository = MemoryRepository()
        val task = task()
        val plan = plan(task.id)
        repository.create(task)
        repository.savePlan(plan)
        repository.transitionStep(plan.id, StepId("read"), StepStatus.PENDING, StepStatus.READY)
        val manifest = manifest().copy(sideEffectClass = SideEffectClass.EXTERNAL)
        val pipeline = ActionExecutionPipeline(
            registry = CapabilityRegistry { manifest },
            policy = ActionPolicy { _, _, digest -> AuthorizationDecision(AuthorizationStatus.ALLOW, digest, "p1", "allowed") },
            approvalGate = ApprovalGate { _, _ -> false },
            executor = CapabilityExecutor { _, _, _ -> error("Must not execute before approval") },
            verifier = PostconditionVerifier { _, _ -> error("Must not verify before execution") },
            journal = object : ExecutionJournal {
                override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) { error("Must not journal dispatch before approval") }
                override suspend fun recordResult(proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String, result: ExecutionResult) = Unit
            }
        )
        val runner = PipelineStepRunner(
            repository,
            ActionProposalFactory { t, p, s -> ActionProposal(t.id, p.id, s.id, manifest.id, 1, "target", mapOf("uri" to "content://selected"), "external action", s.expectedPostcondition) },
            pipeline,
            StepReconciler { _, _, _ -> error("Not a recovery path") }
        )
        val result = runner.run(task, plan, plan.steps.single().copy(status = StepStatus.READY))
        assertIs<StepRunResult.AwaitingApproval>(result)
        assertEquals(StepStatus.READY, repository.loadPlan(plan.id)?.steps?.single()?.status)
    }

    private fun task() = Task(TaskId("task"), "question", TaskStatus.RECEIVED, false, java.time.Instant.EPOCH, java.time.Instant.EPOCH)
    private fun plan(taskId: TaskId) = Plan("plan", taskId, 1, "objective", listOf(PlanStep(StepId("read"), StepType.READ_SOURCE, emptySet(), "source read")), "answer")
    private fun manifest() = CapabilityManifest(CapabilityId("docs.read"), 1, "Read", CapabilityRisk.PRIVATE_READ, SideEffectClass.NONE, false, setOf("uri"), setOf("uri"))

    private class MemoryRepository : TaskRepository {
        private val tasks = mutableMapOf<TaskId, Task>()
        private val plans = mutableMapOf<String, Plan>()
        override suspend fun create(task: Task): Task { tasks[task.id] = task; return task }
        override suspend fun find(taskId: TaskId) = tasks[taskId]
        override suspend fun savePlan(plan: Plan) { plans[plan.id] = plan }
        override suspend fun loadPlan(planId: String) = plans[planId]
        override suspend fun loadLatestPlan(taskId: TaskId) = plans.values.filter { it.taskId == taskId }.maxByOrNull { it.version }
        override suspend fun transition(taskId: TaskId, expected: TaskStatus, next: TaskStatus) {
            val current = checkNotNull(tasks[taskId]); check(current.status == expected); tasks[taskId] = current.copy(status = next)
        }
        override suspend fun transitionStep(planId: String, stepId: StepId, expected: StepStatus, next: StepStatus) {
            val current = checkNotNull(plans[planId])
            plans[planId] = current.copy(steps = current.steps.map { if (it.id == stepId) { check(it.status == expected); it.copy(status = next) } else it })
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
