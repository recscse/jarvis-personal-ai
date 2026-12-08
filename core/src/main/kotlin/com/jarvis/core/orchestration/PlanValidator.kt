package com.jarvis.core.orchestration

import com.jarvis.core.domain.Plan
import com.jarvis.core.domain.PlanValidationResult
import com.jarvis.core.domain.StepId

/** Deterministic structural validation for bounded plans. */
class PlanValidator {
    fun validate(plan: Plan): PlanValidationResult {
        val errors = mutableListOf<String>()
        if (plan.id.isBlank()) errors += "Plan ID must not be blank."
        if (plan.taskId.value.isBlank()) errors += "Task ID must not be blank."
        if (plan.version < 1) errors += "Plan version must be positive."
        if (plan.objective.isBlank()) errors += "Plan objective must not be blank."
        if (plan.expectedFinalOutcome.isBlank()) errors += "Expected final outcome must not be blank."
        if (plan.stopConditions.any { it.isBlank() }) errors += "Stop conditions must not contain blank entries."
        if (plan.steps.isEmpty()) errors += "A plan must contain at least one step."

        val ids = plan.steps.map { it.id }
        if (ids.distinct().size != ids.size) errors += "Step IDs must be unique."
        val idSet = ids.toSet()
        plan.steps.forEach { step ->
            if (step.id.value.isBlank()) errors += "Step IDs must not be blank."
            if (step.expectedPostcondition.isBlank()) errors += "Step ${step.id.value} must define an expected postcondition."
            if (step.id in step.dependsOn) errors += "Step ${step.id.value} cannot depend on itself."
            val missing = step.dependsOn - idSet
            if (missing.isNotEmpty()) errors += "Step ${step.id.value} has unknown dependencies: ${missing.joinToString()}."
        }
        if (errors.isEmpty() && containsCycle(plan)) errors += "Plan dependency graph must be acyclic."
        return PlanValidationResult(errors.isEmpty(), errors)
    }

    private fun containsCycle(plan: Plan): Boolean {
        val dependencies = plan.steps.associate { it.id to it.dependsOn }
        val visiting = mutableSetOf<StepId>()
        val visited = mutableSetOf<StepId>()
        fun visit(id: StepId): Boolean {
            if (id in visiting) return true
            if (id in visited) return false
            visiting += id
            dependencies[id].orEmpty().forEach { dependency -> if (visit(dependency)) return true }
            visiting -= id
            visited += id
            return false
        }
        return dependencies.keys.any(::visit)
    }
}
