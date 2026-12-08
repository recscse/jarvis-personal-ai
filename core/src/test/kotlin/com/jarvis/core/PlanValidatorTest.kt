package com.jarvis.core

import com.jarvis.core.domain.*
import com.jarvis.core.orchestration.PlanValidator
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlanValidatorTest {
    private val validator = PlanValidator()

    @Test fun acceptsAValidDependencyGraph() {
        val a = StepId("a"); val b = StepId("b")
        val plan = Plan("plan-1", TaskId("task-1"), 1, "Answer from selected documents",
            listOf(PlanStep(a, StepType.READ_SOURCE, emptySet(), "Selected source parsed"),
                PlanStep(b, StepType.RETRIEVE_PASSAGES, setOf(a), "Relevant passages retrieved")),
            "Evidence-backed answer")
        assertTrue(validator.validate(plan).valid)
    }

    @Test fun rejectsUnknownDependencies() {
        val plan = Plan("plan-1", TaskId("task-1"), 1, "Objective",
            listOf(PlanStep(StepId("a"), StepType.READ_SOURCE, setOf(StepId("missing")), "Parsed")), "Answer")
        assertFalse(validator.validate(plan).valid)
    }

    @Test fun rejectsDependencyCycles() {
        val a = StepId("a"); val b = StepId("b")
        val plan = Plan("plan-1", TaskId("task-1"), 1, "Objective",
            listOf(PlanStep(a, StepType.READ_SOURCE, setOf(b), "Parsed"),
                PlanStep(b, StepType.RETRIEVE_PASSAGES, setOf(a), "Retrieved")), "Answer")
        assertFalse(validator.validate(plan).valid)
    }
}
