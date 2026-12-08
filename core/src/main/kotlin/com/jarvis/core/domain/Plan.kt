package com.jarvis.core.domain

data class Plan(
    val id: String,
    val taskId: TaskId,
    val version: Int,
    val objective: String,
    val steps: List<PlanStep>,
    val expectedFinalOutcome: String,
    val stopConditions: Set<String> = emptySet()
)

data class PlanValidationResult(val valid: Boolean, val errors: List<String>)
