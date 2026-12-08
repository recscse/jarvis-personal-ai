package com.jarvis.core.ports

import com.jarvis.core.domain.Plan
import com.jarvis.core.domain.Task
import com.jarvis.core.domain.TaskId
import com.jarvis.core.domain.TaskStatus
import com.jarvis.core.domain.StepId
import com.jarvis.core.domain.StepStatus

/** Database-independent persistence boundary for the cognitive core. */
interface TaskRepository {
    suspend fun create(task: Task): Task
    suspend fun find(taskId: TaskId): Task?
    suspend fun savePlan(plan: Plan)
    suspend fun loadPlan(planId: String): Plan?
    suspend fun loadLatestPlan(taskId: TaskId): Plan?

    /** Implementations must atomically compare expected status, update state and append an event. */
    suspend fun transition(taskId: TaskId, expected: TaskStatus, next: TaskStatus)

    /** Atomically compare/update a step and append its lifecycle event. */
    suspend fun transitionStep(planId: String, stepId: StepId, expected: StepStatus, next: StepStatus)
}
