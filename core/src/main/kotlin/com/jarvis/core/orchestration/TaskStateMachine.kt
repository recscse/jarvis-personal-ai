package com.jarvis.core.orchestration

import com.jarvis.core.domain.StepStatus
import com.jarvis.core.domain.TaskStatus

/** Pure transition policy. Persist accepted transitions and lifecycle events atomically. */
class TaskStateMachine {
    private val taskTransitions = mapOf(
        TaskStatus.RECEIVED to setOf(TaskStatus.UNDERSTANDING, TaskStatus.CANCELLED),
        TaskStatus.UNDERSTANDING to setOf(TaskStatus.CONTEXT_GATHERING, TaskStatus.AWAITING_USER_INPUT, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.CONTEXT_GATHERING to setOf(TaskStatus.PLANNING, TaskStatus.AWAITING_USER_INPUT, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.PLANNING to setOf(TaskStatus.PLAN_VALIDATION, TaskStatus.AWAITING_USER_INPUT, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.PLAN_VALIDATION to setOf(TaskStatus.READY_TO_EXECUTE, TaskStatus.PLANNING, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.READY_TO_EXECUTE to setOf(TaskStatus.RUNNING, TaskStatus.AWAITING_APPROVAL, TaskStatus.AWAITING_USER_INPUT, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.RUNNING to setOf(TaskStatus.SYNTHESIZING, TaskStatus.AWAITING_APPROVAL, TaskStatus.AWAITING_USER_INPUT, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.SYNTHESIZING to setOf(TaskStatus.COMPLETED_VERIFIED, TaskStatus.COMPLETED_WITH_LIMITATIONS, TaskStatus.AWAITING_USER_INPUT, TaskStatus.BLOCKED, TaskStatus.FAILED, TaskStatus.CANCELLED),
        TaskStatus.AWAITING_USER_INPUT to setOf(TaskStatus.UNDERSTANDING, TaskStatus.CONTEXT_GATHERING, TaskStatus.PLANNING, TaskStatus.CANCELLED),
        TaskStatus.AWAITING_APPROVAL to setOf(TaskStatus.RUNNING, TaskStatus.CANCELLED, TaskStatus.BLOCKED),
        TaskStatus.BLOCKED to setOf(TaskStatus.UNDERSTANDING, TaskStatus.CONTEXT_GATHERING, TaskStatus.PLANNING, TaskStatus.RUNNING, TaskStatus.CANCELLED),
        TaskStatus.COMPLETED_VERIFIED to emptySet(),
        TaskStatus.COMPLETED_WITH_LIMITATIONS to emptySet(),
        TaskStatus.FAILED to emptySet(),
        TaskStatus.CANCELLED to emptySet()
    )

    private val stepTransitions = mapOf(
        StepStatus.PENDING to setOf(StepStatus.READY, StepStatus.SKIPPED, StepStatus.CANCELLED),
        StepStatus.READY to setOf(StepStatus.RUNNING, StepStatus.SKIPPED, StepStatus.CANCELLED),
        StepStatus.RUNNING to setOf(StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.FAILED, StepStatus.OUTCOME_UNKNOWN, StepStatus.CANCELLED),
        StepStatus.SUCCEEDED_UNVERIFIED to setOf(StepStatus.VERIFIED, StepStatus.FAILED, StepStatus.OUTCOME_UNKNOWN),
        StepStatus.VERIFIED to emptySet(),
        StepStatus.FAILED to setOf(StepStatus.READY, StepStatus.CANCELLED),
        StepStatus.SKIPPED to emptySet(),
        StepStatus.CANCELLED to emptySet(),
        // Unknown outcomes require reconciliation; never blindly transition back to RUNNING.
        StepStatus.OUTCOME_UNKNOWN to setOf(StepStatus.VERIFIED, StepStatus.FAILED)
    )

    fun canTransition(from: TaskStatus, to: TaskStatus): Boolean = to in taskTransitions.getValue(from)
    fun canTransitionStep(from: StepStatus, to: StepStatus): Boolean = to in stepTransitions.getValue(from)

    fun requireTaskTransition(from: TaskStatus, to: TaskStatus) {
        require(canTransition(from, to)) { "Illegal task transition: $from -> $to" }
    }

    fun requireStepTransition(from: StepStatus, to: StepStatus) {
        require(canTransitionStep(from, to)) { "Illegal step transition: $from -> $to" }
    }
}
