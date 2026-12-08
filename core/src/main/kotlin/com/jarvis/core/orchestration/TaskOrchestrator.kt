package com.jarvis.core.orchestration

import com.jarvis.core.domain.*
import com.jarvis.core.ports.TaskRepository

fun interface TaskPlanner {
    suspend fun createPlan(task: Task): Plan
}

/**
 * The runner owns the step's durable execution journal. It must persist RUNNING before dispatch,
 * persist the execution result, and reconcile RUNNING/OUTCOME_UNKNOWN before any retry.
 */
fun interface StepRunner {
    suspend fun run(task: Task, plan: Plan, step: PlanStep): StepRunResult
}

fun interface FinalOutcomeVerifier {
    suspend fun verify(task: Task, plan: Plan): VerificationResult
}

sealed interface StepRunResult {
    data class Verified(val evidenceIds: Set<EvidenceId>) : StepRunResult
    data class AwaitingApproval(val reason: String) : StepRunResult
    data class Blocked(val reason: String) : StepRunResult
    data class Failed(val reason: String) : StepRunResult
    data class OutcomeUnknown(val reason: String) : StepRunResult
}

sealed interface TaskRunResult {
    data class Completed(val verification: VerificationResult) : TaskRunResult
    data class AlreadyCompleted(val status: TaskStatus) : TaskRunResult
    data class CompletedWithLimitations(val verification: VerificationResult) : TaskRunResult
    data class AwaitingApproval(val stepId: StepId, val reason: String) : TaskRunResult
    data class Blocked(val reason: String) : TaskRunResult
    data class Failed(val reason: String) : TaskRunResult
}

/** One authoritative orchestrator owns a task. Durable state is reloaded between lifecycle phases. */
class TaskOrchestrator(
    private val repository: TaskRepository,
    private val planner: TaskPlanner,
    private val stepRunner: StepRunner,
    private val finalVerifier: FinalOutcomeVerifier,
    private val planValidator: PlanValidator = PlanValidator(),
    private val stateMachine: TaskStateMachine = TaskStateMachine()
) {
    suspend fun start(task: Task): TaskRunResult {
        require(task.status == TaskStatus.RECEIVED) { "New tasks must start in RECEIVED state." }
        require(task.id.value.isNotBlank()) { "Task ID must not be blank." }
        require(task.question.isNotBlank()) { "Task goal must not be blank." }
        repository.create(task)
        return run(task.id)
    }

    suspend fun run(taskId: TaskId): TaskRunResult {
        var task = repository.find(taskId) ?: return TaskRunResult.Failed("Task does not exist.")
        if (task.status == TaskStatus.BLOCKED) {
            val existingPlan = repository.loadLatestPlan(taskId)
            task = if (existingPlan != null && planValidator.validate(existingPlan).valid) {
                move(task, TaskStatus.RUNNING)
            } else {
                move(task, TaskStatus.PLANNING)
            }
        }

        // Resume the deterministic understanding/planning pipeline after process death.
        while (task.status in setOf(
                TaskStatus.RECEIVED, TaskStatus.UNDERSTANDING,
                TaskStatus.CONTEXT_GATHERING, TaskStatus.PLANNING,
                TaskStatus.PLAN_VALIDATION, TaskStatus.READY_TO_EXECUTE
            )) {
            when (task.status) {
                TaskStatus.RECEIVED -> task = move(task, TaskStatus.UNDERSTANDING)
                TaskStatus.UNDERSTANDING -> task = move(task, TaskStatus.CONTEXT_GATHERING)
                TaskStatus.CONTEXT_GATHERING -> task = move(task, TaskStatus.PLANNING)
                TaskStatus.PLANNING -> {
                    val plan = planner.createPlan(task)
                    val validation = planValidator.validate(plan)
                    if (plan.taskId != taskId) return block(task, "Planner returned a plan for a different task.")
                    if (!validation.valid) {
                        move(task, TaskStatus.BLOCKED)
                        return TaskRunResult.Blocked(validation.errors.joinToString(" "))
                    }
                    repository.savePlan(plan)
                    task = move(task, TaskStatus.PLAN_VALIDATION)
                }
                TaskStatus.PLAN_VALIDATION -> {
                    val plan = repository.loadLatestPlan(taskId)
                        ?: return block(task, "No persisted plan is available.")
                    val validation = planValidator.validate(plan)
                    task = move(task, if (validation.valid) TaskStatus.READY_TO_EXECUTE else TaskStatus.BLOCKED)
                    if (!validation.valid) return TaskRunResult.Blocked(validation.errors.joinToString(" "))
                }
                TaskStatus.READY_TO_EXECUTE -> task = move(task, TaskStatus.RUNNING)
                else -> break
            }
        }

        if (task.status == TaskStatus.AWAITING_APPROVAL) task = move(task, TaskStatus.RUNNING)
        if (task.status == TaskStatus.SYNTHESIZING) return finalize(task, taskId)
        if (task.status != TaskStatus.RUNNING) {
            return when (task.status) {
                TaskStatus.COMPLETED_VERIFIED, TaskStatus.COMPLETED_WITH_LIMITATIONS -> TaskRunResult.AlreadyCompleted(task.status)
                TaskStatus.FAILED -> TaskRunResult.Failed("Task is in a terminal failed state.")
                TaskStatus.CANCELLED -> TaskRunResult.Failed("Task was cancelled.")
                else -> TaskRunResult.Blocked("Task cannot run from state ${task.status}.")
            }
        }

        val plan = repository.loadLatestPlan(taskId) ?: return block(task, "Persisted plan is missing.")
        val validation = planValidator.validate(plan)
        if (!validation.valid) return block(task, validation.errors.joinToString(" "))

        var remaining = plan.steps.filter { it.status != StepStatus.VERIFIED }.toSet()
        while (remaining.isNotEmpty()) {
            val currentPlan = repository.loadPlan(plan.id) ?: return block(task, "Plan disappeared during execution.")
            val failedStep = currentPlan.steps.firstOrNull {
                it.status == StepStatus.FAILED || it.status == StepStatus.CANCELLED || it.status == StepStatus.SKIPPED
            }
            if (failedStep != null) {
                if (failedStep.status == StepStatus.FAILED) {
                    move(task, TaskStatus.FAILED)
                    return TaskRunResult.Failed("Step ${failedStep.id.value} is ${failedStep.status}.")
                }
                return block(task, "Step ${failedStep.id.value} is ${failedStep.status}.")
            }
            val statusById = currentPlan.steps.associate { it.id to it.status }
            val ready = currentPlan.steps.firstOrNull { step ->
                step.status != StepStatus.VERIFIED &&
                    step.status !in setOf(StepStatus.FAILED, StepStatus.CANCELLED, StepStatus.SKIPPED) &&
                    step.dependsOn.all { statusById[it] == StepStatus.VERIFIED }
            } ?: return block(task, "No executable step remains; dependencies or step states need reconciliation.")

            if (ready.status == StepStatus.PENDING) {
                repository.transitionStep(plan.id, ready.id, StepStatus.PENDING, StepStatus.READY)
            }
            val refreshedPlan = repository.loadPlan(plan.id) ?: return block(task, "Plan could not be reloaded.")
            val refreshedStep = refreshedPlan.steps.first { it.id == ready.id }
            when (val result = stepRunner.run(task, refreshedPlan, refreshedStep)) {
                is StepRunResult.Verified -> {
                    val persisted = repository.loadPlan(plan.id)?.steps?.firstOrNull { it.id == ready.id }
                    if (persisted?.status != StepStatus.VERIFIED) {
                        return block(task, "Step runner reported verification without persisting VERIFIED state.")
                    }
                }
                is StepRunResult.AwaitingApproval -> {
                    val persisted = repository.loadPlan(plan.id)?.steps?.firstOrNull { it.id == ready.id }
                    if (persisted?.status != StepStatus.READY) {
                        return block(task, "Step entered execution before approval was granted.")
                    }
                    move(task, TaskStatus.AWAITING_APPROVAL)
                    return TaskRunResult.AwaitingApproval(ready.id, result.reason)
                }
                is StepRunResult.Blocked -> return block(task, result.reason)
                is StepRunResult.Failed -> {
                    val persisted = repository.loadPlan(plan.id)?.steps?.firstOrNull { it.id == ready.id }
                    if (persisted?.status != StepStatus.FAILED) {
                        return block(task, "Step runner reported failure without persisting FAILED state.")
                    }
                    move(task, TaskStatus.FAILED)
                    return TaskRunResult.Failed(result.reason)
                }
                is StepRunResult.OutcomeUnknown -> {
                    val persisted = repository.loadPlan(plan.id)?.steps?.firstOrNull { it.id == ready.id }
                    if (persisted?.status != StepStatus.OUTCOME_UNKNOWN) {
                        return block(task, "Step runner reported an unknown outcome without persisting it.")
                    }
                    return block(task, result.reason)
                }
            }
            remaining = repository.loadPlan(plan.id)?.steps
                ?.filter { it.status != StepStatus.VERIFIED }?.toSet()
                ?: return block(task, "Plan could not be reloaded after step execution.")
        }

        task = move(task, TaskStatus.SYNTHESIZING)
        return finalize(task, taskId)
    }

    private suspend fun finalize(task: Task, taskId: TaskId): TaskRunResult {
        val plan = repository.loadLatestPlan(taskId)
            ?: return block(task, "Persisted plan is missing during final verification.")
        val finalVerification = finalVerifier.verify(task, plan)
        return if (finalVerification.status == VerificationStatus.VERIFIED) {
            move(task, TaskStatus.COMPLETED_VERIFIED)
            TaskRunResult.Completed(finalVerification)
        } else {
            move(task, TaskStatus.COMPLETED_WITH_LIMITATIONS)
            TaskRunResult.CompletedWithLimitations(finalVerification)
        }
    }

    private suspend fun move(task: Task, next: TaskStatus): Task {
        stateMachine.requireTaskTransition(task.status, next)
        repository.transition(task.id, task.status, next)
        return repository.find(task.id) ?: error("Task disappeared after transition.")
    }

    private suspend fun block(task: Task, reason: String): TaskRunResult.Blocked {
        if (task.status in setOf(TaskStatus.PLANNING, TaskStatus.PLAN_VALIDATION, TaskStatus.RUNNING, TaskStatus.SYNTHESIZING)) {
            move(task, TaskStatus.BLOCKED)
        }
        return TaskRunResult.Blocked(reason)
    }
}
