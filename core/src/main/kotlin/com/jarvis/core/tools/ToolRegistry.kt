package com.jarvis.core.tools

import com.jarvis.core.domain.ActionProposal
import com.jarvis.core.domain.CapabilityId
import com.jarvis.core.domain.StepId
import com.jarvis.core.domain.TaskId
import com.jarvis.core.execution.CapabilityRegistry

/** Immutable set of tool specs with unique model names and capability IDs. */
class ToolRegistry(specs: List<ToolSpec>) {
    val specs: List<ToolSpec> = specs.sortedBy { it.modelName }
    private val byModelName = this.specs.associateBy { it.modelName }
    private val byCapability = this.specs.associateBy { it.manifest.id }

    init {
        require(byModelName.size == specs.size) { "Tool model names must be unique" }
        require(byCapability.size == specs.size) { "Tool capability IDs must be unique" }
    }

    fun find(modelName: String): ToolSpec? = byModelName[modelName]

    fun find(id: CapabilityId): ToolSpec? = byCapability[id]

    fun forDomain(domain: ToolDomain): List<ToolSpec> = specs.filter { it.domain == domain }

    /** Adapter for [com.jarvis.core.execution.ActionExecutionPipeline]. */
    fun asCapabilityRegistry(): CapabilityRegistry = CapabilityRegistry { id -> byCapability[id]?.manifest }

    /** Restricts this registry to the given model names, e.g. the tools that have an executor on this device. */
    fun only(modelNames: Set<String>): ToolRegistry = ToolRegistry(specs.filter { it.modelName in modelNames })
}

/** A validated model proposal (still untrusted: the action pipeline decides). */
sealed interface ToolCall {
    data class Invoke(val spec: ToolSpec, val arguments: Map<String, String>) : ToolCall
    /** The proposer says this turn is not a tool request; hand it to the conversation model. */
    data object RouteToConversation : ToolCall
    /** The right tool, but a required argument is missing; JARVIS should ask for it. */
    data class Clarify(val spec: ToolSpec, val missingArgument: String) : ToolCall
}

/** Converts a validated tool call into the existing pipeline's proposal. */
fun ToolCall.Invoke.toActionProposal(taskId: TaskId, planId: String, stepId: StepId, rationale: String): ActionProposal =
    ActionProposal(
        taskId = taskId,
        planId = planId,
        stepId = stepId,
        capabilityId = spec.manifest.id,
        capabilityVersion = spec.manifest.version,
        target = spec.modelName,
        arguments = arguments,
        rationale = rationale,
        expectedPostcondition = spec.postcondition
    )
