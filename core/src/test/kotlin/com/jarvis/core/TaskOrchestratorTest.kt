package com.jarvis.core

import com.jarvis.core.domain.*
import com.jarvis.core.orchestration.*
import com.jarvis.core.ports.TaskRepository
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TaskOrchestratorTest {
    @Test fun completesOnlyAfterRunnerPersistsVerifiedStepAndFinalVerifierAgrees() = runSuspend {
        val repository = InMemoryTaskRepository()
        val task = newTask()
        val plan = oneStepPlan(task.id)
        val orchestrator = TaskOrchestrator(
            repository = repository,
            planner = TaskPlanner { plan },
            stepRunner = StepRunner { _, p, step ->
                repository.transitionStep(p.id, step.id, StepStatus.READY, StepStatus.RUNNING)
                repository.transitionStep(p.id, step.id, StepStatus.RUNNING, StepStatus.SUCCEEDED_UNVERIFIED)
                repository.transitionStep(p.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.VERIFIED)
                StepRunResult.Verified(emptySet())
            },
            finalVerifier = FinalOutcomeVerifier { _, _ -> verifiedReport() }
        )

        val result = orchestrator.start(task)
        assertIs<TaskRunResult.Completed>(result)
        assertEquals(TaskStatus.COMPLETED_VERIFIED, repository.find(task.id)?.status)
    }

    @Test fun pausesForApprovalAndResumesTheSameDurableTask() = runSuspend {
        val repository = InMemoryTaskRepository()
        val task = newTask()
        val plan = oneStepPlan(task.id)
        var approved = false
        val runner = StepRunner { _, p, step ->
            if (!approved) return@StepRunner StepRunResult.AwaitingApproval("Review this exact action")
            repository.transitionStep(p.id, step.id, StepStatus.READY, StepStatus.RUNNING)
            repository.transitionStep(p.id, step.id, StepStatus.RUNNING, StepStatus.SUCCEEDED_UNVERIFIED)
            repository.transitionStep(p.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.VERIFIED)
            StepRunResult.Verified(emptySet())
        }
        val orchestrator = TaskOrchestrator(
            repository, TaskPlanner { plan }, runner,
            FinalOutcomeVerifier { _, _ -> verifiedReport() }
        )

        val first = orchestrator.start(task)
        assertIs<TaskRunResult.AwaitingApproval>(first)
        assertEquals(TaskStatus.AWAITING_APPROVAL, repository.find(task.id)?.status)
        assertEquals(StepStatus.READY, repository.loadPlan(plan.id)?.steps?.single()?.status)

        approved = true
        val resumed = orchestrator.run(task.id)
        assertIs<TaskRunResult.Completed>(resumed)
        assertEquals(TaskStatus.COMPLETED_VERIFIED, repository.find(task.id)?.status)
    }


    @Test fun resumesInterruptedRunningStepWithoutRegeneratingPlan() = runSuspend {
        val repository = InMemoryTaskRepository()
        val task = newTask().copy(status = TaskStatus.RUNNING)
        val plan = oneStepPlan(task.id).copy(steps = oneStepPlan(task.id).steps.map { it.copy(status = StepStatus.RUNNING) })
        repository.create(task)
        repository.savePlan(plan)
        val orchestrator = TaskOrchestrator(
            repository,
            TaskPlanner { error("A persisted plan must be reused during recovery") },
            StepRunner { _, p, step ->
                assertEquals(StepStatus.RUNNING, step.status)
                repository.transitionStep(p.id, step.id, StepStatus.RUNNING, StepStatus.SUCCEEDED_UNVERIFIED)
                repository.transitionStep(p.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.VERIFIED)
                StepRunResult.Verified(emptySet())
            },
            FinalOutcomeVerifier { _, _ -> verifiedReport() }
        )
        val result = orchestrator.run(task.id)
        assertIs<TaskRunResult.Completed>(result)
        assertEquals(TaskStatus.COMPLETED_VERIFIED, repository.find(task.id)?.status)
    }

    @Test fun resumesFinalVerificationAfterProcessDeath() = runSuspend {
        val repository = InMemoryTaskRepository()
        val task = newTask().copy(status = TaskStatus.SYNTHESIZING)
        val plan = oneStepPlan(task.id).copy(steps = oneStepPlan(task.id).steps.map { it.copy(status = StepStatus.VERIFIED) })
        repository.create(task)
        repository.savePlan(plan)
        val orchestrator = TaskOrchestrator(
            repository,
            TaskPlanner { error("Planner must not run during final verification recovery") },
            StepRunner { _, _, _ -> error("All plan steps are already verified") },
            FinalOutcomeVerifier { _, _ -> verifiedReport() }
        )
        val result = orchestrator.run(task.id)
        assertIs<TaskRunResult.Completed>(result)
        assertEquals(TaskStatus.COMPLETED_VERIFIED, repository.find(task.id)?.status)
    }

    @Test fun refusesRunnerClaimOfVerificationWithoutPersistedVerifiedState() = runSuspend {
        val repository = InMemoryTaskRepository()
        val task = newTask()
        val plan = oneStepPlan(task.id)
        val orchestrator = TaskOrchestrator(
            repository, TaskPlanner { plan },
            StepRunner { _, _, _ -> StepRunResult.Verified(emptySet()) },
            FinalOutcomeVerifier { _, _ -> verifiedReport() }
        )
        val result = orchestrator.start(task)
        assertIs<TaskRunResult.Blocked>(result)
        assertEquals(TaskStatus.BLOCKED, repository.find(task.id)?.status)
    }

    private fun newTask() = Task(
        TaskId("task-test"), "Answer from selected document", TaskStatus.RECEIVED,
        false, java.time.Instant.EPOCH, java.time.Instant.EPOCH
    )

    private fun oneStepPlan(taskId: TaskId): Plan = Plan(
        id = "plan-test", taskId = taskId, version = 1,
        objective = "Read selected document and answer",
        steps = listOf(PlanStep(StepId("read"), StepType.READ_SOURCE, emptySet(), "Document text extracted")),
        expectedFinalOutcome = "Answer supported by evidence"
    )

    private fun verifiedReport() = VerificationResult(
        VerificationStatus.VERIFIED, "Answer supported by evidence",
        listOf("Evidence checked"), emptySet(), "All final checks passed"
    )

    private class InMemoryTaskRepository : TaskRepository {
        private val tasks = mutableMapOf<TaskId, Task>()
        private val plans = mutableMapOf<String, Plan>()

        override suspend fun create(task: Task): Task { tasks[task.id] = task; return task }
        override suspend fun find(taskId: TaskId): Task? = tasks[taskId]
        override suspend fun savePlan(plan: Plan) { plans[plan.id] = plan }
        override suspend fun loadPlan(planId: String): Plan? = plans[planId]
        override suspend fun loadLatestPlan(taskId: TaskId): Plan? = plans.values.filter { it.taskId == taskId }.maxByOrNull { it.version }

        override suspend fun transition(taskId: TaskId, expected: TaskStatus, next: TaskStatus) {
            val current = tasks[taskId] ?: error("Missing task")
            check(current.status == expected)
            tasks[taskId] = current.copy(status = next)
        }

        override suspend fun transitionStep(planId: String, stepId: StepId, expected: StepStatus, next: StepStatus) {
            val plan = plans[planId] ?: error("Missing plan")
            val steps = plan.steps.map { step ->
                if (step.id == stepId) {
                    check(step.status == expected)
                    step.copy(status = next)
                } else step
            }
            plans[planId] = plan.copy(steps = steps)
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
