package com.jarvis.core

import com.jarvis.core.domain.StepStatus
import com.jarvis.core.domain.TaskStatus
import com.jarvis.core.orchestration.TaskStateMachine
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TaskStateMachineTest {
    private val machine = TaskStateMachine()

    @Test fun permitsNormalReadOnlyTaskLifecycle() {
        val path = listOf(TaskStatus.RECEIVED, TaskStatus.UNDERSTANDING, TaskStatus.CONTEXT_GATHERING,
            TaskStatus.PLANNING, TaskStatus.PLAN_VALIDATION, TaskStatus.READY_TO_EXECUTE,
            TaskStatus.RUNNING, TaskStatus.SYNTHESIZING, TaskStatus.COMPLETED_VERIFIED)
        path.zipWithNext().forEach { (from, to) -> assertTrue(machine.canTransition(from, to), "$from -> $to") }
    }

    @Test fun terminalTaskCannotBeReopened() {
        assertFalse(machine.canTransition(TaskStatus.COMPLETED_VERIFIED, TaskStatus.RUNNING))
        assertFalse(machine.canTransition(TaskStatus.CANCELLED, TaskStatus.UNDERSTANDING))
    }

    @Test fun awaitingApprovalCanResumeOrCancel() {
        assertTrue(machine.canTransition(TaskStatus.AWAITING_APPROVAL, TaskStatus.RUNNING))
        assertTrue(machine.canTransition(TaskStatus.AWAITING_APPROVAL, TaskStatus.CANCELLED))
        assertFalse(machine.canTransition(TaskStatus.AWAITING_APPROVAL, TaskStatus.COMPLETED_VERIFIED))
    }

    @Test fun unknownStepOutcomeCannotBeBlindlyRetried() {
        assertFalse(machine.canTransitionStep(StepStatus.OUTCOME_UNKNOWN, StepStatus.RUNNING))
        assertTrue(machine.canTransitionStep(StepStatus.OUTCOME_UNKNOWN, StepStatus.VERIFIED))
        assertTrue(machine.canTransitionStep(StepStatus.OUTCOME_UNKNOWN, StepStatus.FAILED))
    }
}
