package com.jarvis.core.orchestration

import com.jarvis.core.domain.*
import com.jarvis.core.execution.ActionExecutionPipeline
import com.jarvis.core.execution.ActionPipelineResult
import com.jarvis.core.ports.TaskRepository

fun interface ActionProposalFactory {
    suspend fun create(task: Task, plan: Plan, step: PlanStep): ActionProposal
}

/**
 * Reconciles interrupted steps rather than replaying them. The injected reconciler must use
 * capability-specific read-after-write evidence and persist any resulting step transition.
 */
fun interface StepReconciler {
    suspend fun reconcile(task: Task, plan: Plan, step: PlanStep): StepRunResult
}

class PipelineStepRunner(
    private val repository: TaskRepository,
    private val proposalFactory: ActionProposalFactory,
    private val pipeline: ActionExecutionPipeline,
    private val reconciler: StepReconciler
) : StepRunner {
    override suspend fun run(task: Task, plan: Plan, step: PlanStep): StepRunResult {
        if (step.status != StepStatus.READY) {
            return when (step.status) {
                StepStatus.RUNNING, StepStatus.OUTCOME_UNKNOWN, StepStatus.SUCCEEDED_UNVERIFIED ->
                    reconciler.reconcile(task, plan, step)
                StepStatus.FAILED -> StepRunResult.Failed("Step is already marked failed.")
                StepStatus.CANCELLED, StepStatus.SKIPPED -> StepRunResult.Blocked("Step is not executable in state ${step.status}.")
                StepStatus.PENDING -> StepRunResult.Blocked("Step must be READY before execution.")
                StepStatus.VERIFIED -> StepRunResult.Verified(emptySet())
                StepStatus.READY -> error("Unreachable")
            }
        }

        val proposal = proposalFactory.create(task, plan, step)
        if (proposal.taskId != task.id || proposal.planId != plan.id || proposal.stepId != step.id) {
            return StepRunResult.Blocked("Action proposal does not match the current task, plan and step.")
        }
        return when (val result = pipeline.run(proposal)) {
            is ActionPipelineResult.Rejected -> StepRunResult.Blocked(result.reason)
            is ActionPipelineResult.AwaitingApproval -> StepRunResult.AwaitingApproval(result.reason)
            is ActionPipelineResult.Finished -> finishStep(plan, step, result)
        }
    }

    private suspend fun finishStep(
        plan: Plan,
        step: PlanStep,
        result: ActionPipelineResult.Finished
    ): StepRunResult {
        val persisted = repository.loadPlan(plan.id)?.steps?.firstOrNull { it.id == step.id }
            ?: return StepRunResult.Blocked("Step state could not be reloaded after execution.")
        if (persisted.status == StepStatus.FAILED) {
            return StepRunResult.Failed(result.execution.errorCode ?: "Capability execution failed.")
        }
        if (persisted.status == StepStatus.OUTCOME_UNKNOWN) {
            return StepRunResult.OutcomeUnknown(result.verification.explanation)
        }
        if (persisted.status != StepStatus.SUCCEEDED_UNVERIFIED) {
            return StepRunResult.Blocked("Execution result was not durably journaled before verification.")
        }
        return when (result.verification.status) {
            VerificationStatus.VERIFIED -> {
                repository.transitionStep(plan.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.VERIFIED)
                StepRunResult.Verified(result.verification.evidenceIds)
            }
            VerificationStatus.NOT_VERIFIED -> {
                repository.transitionStep(plan.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.FAILED)
                StepRunResult.Failed(result.verification.explanation)
            }
            VerificationStatus.INCONCLUSIVE -> {
                repository.transitionStep(plan.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.OUTCOME_UNKNOWN)
                StepRunResult.OutcomeUnknown(result.verification.explanation)
            }
        }
    }
}
