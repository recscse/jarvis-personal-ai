package com.jarvis.core.orchestration

import com.jarvis.core.conversation.ConversationOrchestrator
import com.jarvis.core.conversation.ConversationTurnResult
import com.jarvis.core.domain.*
import com.jarvis.core.execution.*
import com.jarvis.core.ports.TaskRepository
import com.jarvis.core.routing.RouteDecision
import com.jarvis.core.routing.TurnRouter
import com.jarvis.core.tools.ReplyComposer
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolSpec
import com.jarvis.core.tools.toActionProposal
import java.time.Instant
import java.util.UUID

sealed interface CentralTaskEntryResult {
    data class Completed(
        val taskId: TaskId,
        val answer: String,
        val evidence: List<com.jarvis.core.conversation.ConversationEvidence>,
        val verification: VerificationResult,
        /** Set when a phone tool, not the conversation model, produced the answer. */
        val toolName: String? = null
    ) : CentralTaskEntryResult

    data class NotCompleted(
        val taskId: TaskId,
        val result: TaskRunResult,
        val message: String,
        val toolName: String? = null
    ) : CentralTaskEntryResult

    /** The turn needs an Android permission the user has not granted. No task was created and nothing ran. */
    data class PermissionRequired(val toolName: String, val permissions: Set<String>, val message: String) : CentralTaskEntryResult

    /** The tool is clear but a required detail is missing. No task was created and nothing ran. */
    data class Clarification(val toolName: String, val question: String) : CentralTaskEntryResult
}

/** A tool the app can actually run on this device: its trusted spec plus executor and independent verifier. */
class ToolBinding(
    val spec: ToolSpec,
    val executor: CapabilityExecutor,
    val verifier: PostconditionVerifier,
    /** Android permissions from [ToolSpec.requiredAndroidPermissions] that are not currently granted. */
    val missingPermissions: () -> Set<String> = { emptySet() }
)

/**
 * The single entry point for a user turn.
 *
 * Every turn that runs anything is a durable, one-step task owned by the existing [TaskOrchestrator]:
 * - a phone tool turn, when the [TurnRouter] proposes a call to a bound tool (SPECIALIST_MODELS_SPEC §2);
 * - otherwise a conversational turn through the local conversation capability.
 *
 * Router and model output are untrusted proposals; the action pipeline authorises, journals, executes and verifies.
 * Tool replies come from [ReplyComposer] using only the verified result.
 */
class CentralTaskEntry(
    private val repository: TaskRepository,
    private val journal: ExecutionJournal,
    private val conversation: ConversationOrchestrator,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val toolRouter: TurnRouter? = null,
    toolBindings: List<ToolBinding> = emptyList(),
    private val isDeviceLocked: () -> Boolean = { false },
    private val replyComposer: ReplyComposer = ReplyComposer()
) {
    private val bindings: Map<String, ToolBinding> = toolBindings.associateBy { it.spec.modelName }

    init {
        require(bindings.size == toolBindings.size) { "Each tool may be bound only once" }
    }

    /** True when this text would be handled by a phone tool, so the conversation model is not needed. */
    fun routesToTool(message: String): Boolean = when (val decision = route(message.trim())) {
        is RouteDecision.DirectToolCall -> decision.call.spec.modelName in bindings
        is RouteDecision.Clarify -> decision.call.spec.modelName in bindings
        else -> false
    }

    suspend fun submit(
        message: String,
        onPartial: (String) -> Unit = {}
    ): CentralTaskEntryResult {
        val question = message.trim()
        require(question.isNotBlank()) { "Message cannot be blank." }
        require(question.length <= MAX_MESSAGE_CHARACTERS) { "Message is too long." }

        when (val decision = route(question)) {
            is RouteDecision.DirectToolCall -> bindings[decision.call.spec.modelName]?.let {
                return submitToolTurn(question, decision.call, it, decision.source)
            }
            is RouteDecision.Clarify -> if (decision.call.spec.modelName in bindings) {
                return CentralTaskEntryResult.Clarification(decision.call.spec.modelName, replyComposer.clarify(decision.call))
            }
            else -> Unit
        }
        return submitConversationTurn(question, onPartial)
    }

    private fun route(question: String): RouteDecision =
        if (question.isBlank()) RouteDecision.Conversation else toolRouter?.route(question) ?: RouteDecision.Conversation

    private suspend fun submitConversationTurn(question: String, onPartial: (String) -> Unit): CentralTaskEntryResult {
        val task = newTask(question)
        var generated: ConversationTurnResult? = null
        val capabilityId = CapabilityId(CAPABILITY_ID)
        val manifest = CapabilityManifest(
            id = capabilityId,
            version = 1,
            description = "Generate a response using the local conversation model and user-selected local document context.",
            risk = CapabilityRisk.PRIVATE_READ,
            sideEffectClass = SideEffectClass.NONE,
            requiresApproval = false,
            allowedArgumentNames = setOf("message"),
            requiredArgumentNames = setOf("message")
        )
        val step = SingleStepTask(
            manifest = manifest,
            planSuffix = "conversation-v1",
            objective = "Understand the user's turn and generate a local conversational response.",
            stepId = StepId("generate-response"),
            stepType = StepType.SYNTHESIZE,
            stepPostcondition = "A non-empty local conversational response has been generated.",
            finalOutcome = "A response is available to return to the user.",
            stopCondition = "Stop if the local model is unavailable or response generation fails.",
            policyVersion = "local-conversation-v1",
            policyReason = "Local model generation has no external side effect.",
            proposal = { current, plan, planStep ->
                ActionProposal(
                    taskId = current.id,
                    planId = plan.id,
                    stepId = planStep.id,
                    capabilityId = capabilityId,
                    capabilityVersion = manifest.version,
                    target = "local-model",
                    arguments = mapOf("message" to current.question),
                    rationale = "Generate the response for the current user turn.",
                    expectedPostcondition = planStep.expectedPostcondition
                )
            },
            executor = CapabilityExecutor { proposal, _, _ ->
                val prompt = proposal.arguments["message"]
                    ?: return@CapabilityExecutor ExecutionResult(
                        ExecutionId(newId()), ExecutionStatus.REJECTED, SideEffectState.NOT_STARTED,
                        errorCode = "MISSING_MESSAGE"
                    )
                try {
                    val response = conversation.respond(prompt, onPartial)
                    generated = response
                    ExecutionResult(
                        executionId = ExecutionId(newId()),
                        status = ExecutionStatus.SUCCEEDED,
                        sideEffectState = SideEffectState.NOT_STARTED,
                        output = mapOf(
                            "answer" to response.answer,
                            "evidence_count" to response.evidence.size.toString()
                        )
                    )
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    ExecutionResult(
                        executionId = ExecutionId(newId()),
                        status = ExecutionStatus.FAILED,
                        sideEffectState = SideEffectState.NOT_STARTED,
                        errorCode = failure.javaClass.simpleName
                    )
                }
            },
            verifier = PostconditionVerifier { proposal, execution ->
                val answer = execution.output["answer"]
                val valid = execution.status == ExecutionStatus.SUCCEEDED &&
                    !answer.isNullOrBlank() &&
                    generated?.answer == answer
                VerificationResult(
                    status = if (valid) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                    expectedPostcondition = proposal.expectedPostcondition,
                    observedFacts = if (valid) listOf("A non-empty local response was generated.") else emptyList(),
                    evidenceIds = emptySet(),
                    explanation = if (valid) {
                        "Response generation completed. This verifies completion of generation, not the factual accuracy of the model's answer."
                    } else {
                        "The local model did not produce a verifiable non-empty response."
                    }
                )
            },
            interruptedRunning = "Response generation was interrupted before its result was durably recorded. Submit a new turn; the previous attempt was not replayed.",
            interruptedUnverified = "A response was generated but its postcondition was not durably verified before interruption. Submit a new turn; the previous attempt was not replayed.",
            blocked = "The previous response-generation outcome requires reconciliation. It was not replayed automatically.",
            finalValid = { !generated?.answer.isNullOrBlank() },
            finalVerifiedFact = "The response-generation step is durably VERIFIED.",
            finalVerifiedExplanation = "Response generation completed; factual accuracy remains a separate evaluation.",
            finalFailedExplanation = "The response-generation postcondition was not established."
        )

        return when (val result = runSingleStepTask(task, step)) {
            is TaskRunResult.Completed -> {
                val response = generated
                if (response == null || response.answer.isBlank()) {
                    CentralTaskEntryResult.NotCompleted(task.id, TaskRunResult.Failed("Verified response was not available to the caller."), "JARVIS could not retrieve the completed response.")
                } else {
                    CentralTaskEntryResult.Completed(task.id, response.answer, response.evidence, result.verification)
                }
            }
            else -> notCompleted(task.id, result, toolName = null, fallbackMessage = null)
        }
    }

    private suspend fun submitToolTurn(
        question: String, call: ToolCall.Invoke, binding: ToolBinding, source: String
    ): CentralTaskEntryResult {
        val spec = binding.spec
        val missing = binding.missingPermissions()
        if (missing.isNotEmpty()) {
            return CentralTaskEntryResult.PermissionRequired(
                spec.modelName, missing, "JARVIS needs your permission for this. Allow it, then ask again."
            )
        }
        val task = newTask(question)
        var execution: ExecutionResult? = null
        var verification: VerificationResult? = null
        val step = SingleStepTask(
            manifest = spec.manifest,
            planSuffix = "tool-${spec.modelName}-v1",
            objective = "Run the phone tool ${spec.modelName} for the user's turn and report its verified result.",
            stepId = StepId("invoke-${spec.modelName.replace('_', '-')}"),
            stepType = StepType.INVOKE_TOOL,
            stepPostcondition = spec.postcondition,
            finalOutcome = "The verified result of ${spec.modelName} is available to return to the user.",
            stopCondition = "Stop if the tool is unavailable, not authorised, fails or cannot be verified.",
            policyVersion = "phone-tools-v1",
            policyReason = if (spec.manifest.requiresApproval) "This tool requires the owner's approval."
            else "Registered phone tool without approval requirement.",
            proposal = { current, plan, planStep ->
                call.toActionProposal(current.id, plan.id, planStep.id, "Routed by $source to ${spec.modelName}.")
            },
            executor = CapabilityExecutor { proposal, manifest, key ->
                try {
                    binding.executor.execute(proposal, manifest, key).also { execution = it }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    ExecutionResult(
                        ExecutionId(newId()), ExecutionStatus.FAILED, SideEffectState.NOT_STARTED,
                        errorCode = failure.javaClass.simpleName
                    ).also { execution = it }
                }
            },
            verifier = PostconditionVerifier { proposal, result ->
                binding.verifier.verify(proposal, result).also { verification = it }
            },
            interruptedRunning = "The phone tool was interrupted before its result was durably recorded. Ask again; the previous attempt was not replayed.",
            interruptedUnverified = "The phone tool ran but its result was not durably verified before interruption. Ask again; the previous attempt was not replayed.",
            blocked = "The previous phone-tool outcome requires reconciliation. It was not replayed automatically.",
            finalValid = { verification?.status == VerificationStatus.VERIFIED },
            finalVerifiedFact = "The phone-tool step is durably VERIFIED.",
            finalVerifiedExplanation = "The tool's postcondition was independently verified.",
            finalFailedExplanation = "The tool's postcondition was not established."
        )
        val result = runSingleStepTask(task, step)
        val executed = execution
        val verified = verification
        val reply = if (executed != null && verified != null) {
            replyComposer.compose(spec, executed, verified, isDeviceLocked())
        } else null
        return when (result) {
            is TaskRunResult.Completed -> CentralTaskEntryResult.Completed(
                task.id, reply ?: GENERIC_TOOL_DONE, emptyList(), result.verification, spec.modelName
            )
            else -> notCompleted(task.id, result, spec.modelName, fallbackMessage = reply ?: GENERIC_TOOL_FAILURE)
        }
    }

    private fun notCompleted(taskId: TaskId, result: TaskRunResult, toolName: String?, fallbackMessage: String?) =
        when (result) {
            is TaskRunResult.Completed -> error("not a failure")
            is TaskRunResult.AlreadyCompleted -> CentralTaskEntryResult.NotCompleted(
                taskId, result, "The task was already completed; its response is not available in this active session.", toolName
            )
            is TaskRunResult.CompletedWithLimitations ->
                CentralTaskEntryResult.NotCompleted(taskId, result, fallbackMessage ?: result.verification.explanation, toolName)
            is TaskRunResult.AwaitingApproval ->
                CentralTaskEntryResult.NotCompleted(taskId, result, result.reason, toolName)
            is TaskRunResult.Blocked ->
                CentralTaskEntryResult.NotCompleted(taskId, result, fallbackMessage ?: result.reason, toolName)
            is TaskRunResult.Failed ->
                CentralTaskEntryResult.NotCompleted(taskId, result, fallbackMessage ?: result.reason, toolName)
        }

    private fun newTask(question: String): Task {
        val timestamp = now()
        return Task(
            id = TaskId(newId()),
            question = question,
            status = TaskStatus.RECEIVED,
            onlineResearchEnabled = false,
            createdAt = timestamp,
            updatedAt = timestamp
        )
    }

    /** Everything that differs between one-step task kinds; the durable lifecycle around it is shared. */
    private class SingleStepTask(
        val manifest: CapabilityManifest,
        val planSuffix: String,
        val objective: String,
        val stepId: StepId,
        val stepType: StepType,
        val stepPostcondition: String,
        val finalOutcome: String,
        val stopCondition: String,
        val policyVersion: String,
        val policyReason: String,
        val proposal: (Task, Plan, PlanStep) -> ActionProposal,
        val executor: CapabilityExecutor,
        val verifier: PostconditionVerifier,
        val interruptedRunning: String,
        val interruptedUnverified: String,
        val blocked: String,
        val finalValid: () -> Boolean,
        val finalVerifiedFact: String,
        val finalVerifiedExplanation: String,
        val finalFailedExplanation: String
    )

    private suspend fun runSingleStepTask(task: Task, step: SingleStepTask): TaskRunResult {
        val manifest = step.manifest
        val pipeline = ActionExecutionPipeline(
            registry = CapabilityRegistry { requested -> manifest.takeIf { requested == manifest.id } },
            policy = ActionPolicy { _, registered, digest ->
                AuthorizationDecision(
                    status = if (registered.requiresApproval) AuthorizationStatus.NEEDS_APPROVAL else AuthorizationStatus.ALLOW,
                    actionDigest = digest,
                    policyVersion = step.policyVersion,
                    reason = step.policyReason
                )
            },
            // No approval UI exists yet, so nothing that needs approval can run.
            approvalGate = ApprovalGate { _, _ -> false },
            executor = step.executor,
            verifier = step.verifier,
            journal = journal
        )
        val taskOrchestrator = TaskOrchestrator(
            repository = repository,
            planner = TaskPlanner { current ->
                Plan(
                    id = "${current.id.value}-${step.planSuffix}",
                    taskId = current.id,
                    version = 1,
                    objective = step.objective,
                    steps = listOf(
                        PlanStep(
                            id = step.stepId,
                            type = step.stepType,
                            dependsOn = emptySet(),
                            expectedPostcondition = step.stepPostcondition
                        )
                    ),
                    expectedFinalOutcome = step.finalOutcome,
                    stopConditions = setOf(step.stopCondition)
                )
            },
            stepRunner = PipelineStepRunner(
                repository = repository,
                proposalFactory = ActionProposalFactory { current, plan, planStep -> step.proposal(current, plan, planStep) },
                pipeline = pipeline,
                reconciler = StepReconciler { _, plan, planStep ->
                    when (planStep.status) {
                        StepStatus.RUNNING -> {
                            repository.transitionStep(plan.id, planStep.id, StepStatus.RUNNING, StepStatus.OUTCOME_UNKNOWN)
                            StepRunResult.OutcomeUnknown(step.interruptedRunning)
                        }
                        StepStatus.SUCCEEDED_UNVERIFIED -> {
                            repository.transitionStep(plan.id, planStep.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.OUTCOME_UNKNOWN)
                            StepRunResult.OutcomeUnknown(step.interruptedUnverified)
                        }
                        else -> StepRunResult.Blocked(step.blocked)
                    }
                }
            ),
            finalVerifier = FinalOutcomeVerifier { _, plan ->
                val stepVerified = plan.steps.singleOrNull()?.status == StepStatus.VERIFIED
                val valid = stepVerified && step.finalValid()
                VerificationResult(
                    status = if (valid) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                    expectedPostcondition = plan.expectedFinalOutcome,
                    observedFacts = if (valid) listOf(step.finalVerifiedFact) else emptyList(),
                    evidenceIds = emptySet(),
                    explanation = if (valid) step.finalVerifiedExplanation else step.finalFailedExplanation
                )
            }
        )
        return taskOrchestrator.start(task)
    }

    companion object {
        const val MAX_MESSAGE_CHARACTERS = 2_000
        const val CAPABILITY_ID = "conversation.generate_response"
        private const val GENERIC_TOOL_FAILURE = "Sorry, I couldn't do that."
        private const val GENERIC_TOOL_DONE = "Done."
    }
}
