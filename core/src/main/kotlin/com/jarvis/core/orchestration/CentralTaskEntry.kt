package com.jarvis.core.orchestration

import com.jarvis.core.conversation.ConversationOrchestrator
import com.jarvis.core.conversation.ConversationTurnResult
import com.jarvis.core.domain.*
import com.jarvis.core.execution.*
import com.jarvis.core.ports.TaskRepository
import com.jarvis.core.routing.RouteDecision
import com.jarvis.core.routing.SpokenDuration
import com.jarvis.core.routing.SpokenTime
import com.jarvis.core.routing.TurnRouter
import com.jarvis.core.routing.TurnRouterStage
import com.jarvis.core.routing.normalizeUtterance
import com.jarvis.core.tools.ArgType
import com.jarvis.core.tools.ArgumentNormalizer
import com.jarvis.core.tools.ReplyComposer
import com.jarvis.core.tools.ToolCall
import com.jarvis.core.tools.ToolSpec
import com.jarvis.core.tools.toActionProposal
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

    /**
     * Android accepted the request but its effect could not be independently confirmed (for example an app launch).
     * The task is durably recorded with an unknown outcome and is never replayed automatically.
     */
    data class Requested(val taskId: TaskId, val toolName: String, val message: String) : CentralTaskEntryResult

    /** The tool cannot run for this request (for example no installed app matches). No task was created. */
    data class Declined(val toolName: String, val message: String) : CentralTaskEntryResult
}

/** Outcome of [ToolBinding.prepare], which runs before any task is created. */
sealed interface ToolPreparation {
    data class Ready(val call: ToolCall.Invoke) : ToolPreparation
    data class Clarify(val missingArgument: String, val question: String) : ToolPreparation
    data class Decline(val message: String) : ToolPreparation
}

/**
 * A tool the app can actually run on this device: its trusted spec plus executor and independent verifier.
 *
 * Side-effect convention for the existing pipeline: an executor reports `SideEffectState.CONFIRMED` when Android
 * accepted the request, and the verifier then decides VERIFIED (read back), INCONCLUSIVE (no read-back possible) or
 * NOT_VERIFIED. An executor that cannot tell whether Android accepted reports UNKNOWN.
 */
class ToolBinding(
    val spec: ToolSpec,
    val executor: CapabilityExecutor,
    val verifier: PostconditionVerifier,
    /** Android permissions from [ToolSpec.requiredAndroidPermissions] that are not currently granted. */
    val missingPermissions: () -> Set<String> = { emptySet() },
    /** Resolves arguments against the device (e.g. an app name) before a task exists; may ask or decline instead. */
    val prepare: suspend (ToolCall.Invoke) -> ToolPreparation = { ToolPreparation.Ready(it) }
)

/** Clarification behaviour as configuration (decision D-005). */
data class ClarificationSettings(
    /** How long JARVIS waits for the answer to "For what time?" before treating the next turn as new. */
    val timeout: Duration = Duration.ofSeconds(90),
    /** Replies that abandon the pending question. */
    val cancelPhrases: List<String> = listOf(
        "cancel", "never mind", "nevermind", "forget it", "leave it", "no", "nothing", "rehne do", "chhodo", "chodo",
        "kuch nahi", "रहने दो", "छोड़ो", "कुछ नहीं"
    ),
    val cancelledReply: String = "Okay, I've cancelled that."
) {
    init {
        require(!timeout.isNegative && !timeout.isZero && timeout <= Duration.ofMinutes(10)) { "timeout must be within 10 minutes" }
        require(cancelPhrases.all { it == normalizeUtterance(it) && it.isNotBlank() }) { "cancelPhrases must be normalised" }
    }
}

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
    private val replyComposer: ReplyComposer = ReplyComposer(),
    private val clarification: ClarificationSettings = ClarificationSettings(),
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /**
     * Adopted, switched-on micro-model stage (spec §5, phase P6), consulted only after [toolRouter] found nothing.
     * It is slow compared with rules, so it runs only in suspending calls, on [specialistDispatcher].
     */
    private val specialistRouter: () -> TurnRouterStage? = { null },
    private val specialistDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val bindings: Map<String, ToolBinding> = toolBindings.associateBy { it.spec.modelName }

    /** The question JARVIS just asked for a tool, held in memory only. Callers submit one turn at a time. */
    private data class PendingClarification(val call: ToolCall.Invoke, val missingArgument: String, val askedAt: Instant)

    @Volatile private var pending: PendingClarification? = null

    /** Last specialist decision, so a preview followed by the same turn costs one inference, not two. */
    private data class SpecialistPreview(val router: TurnRouterStage, val text: String, val decision: RouteDecision?)

    @Volatile private var specialistPreview: SpecialistPreview? = null

    init {
        require(bindings.size == toolBindings.size) { "Each tool may be bound only once" }
    }

    /** True when this text would be handled by a phone tool, so the conversation model is not needed. */
    fun routesToTool(message: String): Boolean {
        val text = message.trim()
        if (activePending() != null && (isCancel(text) || answerPending(text) != null)) return true
        return when (val decision = route(text)) {
            is RouteDecision.DirectToolCall -> decision.call.spec.modelName in bindings
            is RouteDecision.Clarify -> decision.call.spec.modelName in bindings
            else -> false
        }
    }

    /**
     * Like [routesToTool], but also asks the adopted micro-models (off the calling thread). Use it before deciding that a
     * turn needs the conversation model; [routesToTool] alone stays rules-only so it is cheap enough for UI state.
     */
    suspend fun routesToToolIncludingSpecialists(message: String): Boolean {
        if (routesToTool(message)) return true
        return when (val decision = specialistRoute(message.trim())) {
            is RouteDecision.DirectToolCall -> decision.call.spec.modelName in bindings
            is RouteDecision.Clarify -> decision.call.spec.modelName in bindings
            else -> false
        }
    }

    suspend fun submit(
        message: String,
        onPartial: (String) -> Unit = {}
    ): CentralTaskEntryResult {
        val question = message.trim()
        require(question.isNotBlank()) { "Message cannot be blank." }
        require(question.length <= MAX_MESSAGE_CHARACTERS) { "Message is too long." }

        // An answer to the question JARVIS just asked ("For what time?" → "6 am") completes that tool call,
        // unless the new turn is itself a different tool request.
        activePending()?.let { waiting ->
            pending = null
            if (isCancel(question)) return CentralTaskEntryResult.Declined(waiting.call.spec.modelName, clarification.cancelledReply)
            val routed = fullRoute(question)
            if (routed !is RouteDecision.DirectToolCall && routed !is RouteDecision.Clarify) {
                answerPending(question, waiting)?.let { completed ->
                    bindings[completed.spec.modelName]?.let { return prepareAndRun(question, completed, it, "clarification") }
                }
            }
        }
        when (val decision = fullRoute(question)) {
            is RouteDecision.DirectToolCall -> bindings[decision.call.spec.modelName]?.let {
                return prepareAndRun(question, decision.call, it, decision.source)
            }
            is RouteDecision.Clarify -> if (decision.call.spec.modelName in bindings) {
                return askFor(ToolCall.Invoke(decision.call.spec, emptyMap()), decision.call.missingArgument, replyComposer.clarify(decision.call))
            }
            else -> Unit
        }
        return submitConversationTurn(question, onPartial)
    }

    private suspend fun prepareAndRun(question: String, call: ToolCall.Invoke, binding: ToolBinding, source: String): CentralTaskEntryResult {
        val missing = binding.missingPermissions()
        if (missing.isNotEmpty()) {
            return CentralTaskEntryResult.PermissionRequired(
                binding.spec.modelName, missing, "JARVIS needs your permission for this. Allow it, then ask again."
            )
        }
        return when (val prepared = binding.prepare(call)) {
            is ToolPreparation.Ready -> {
                if (prepared.call.spec != binding.spec) return CentralTaskEntryResult.Declined(binding.spec.modelName, GENERIC_TOOL_FAILURE)
                submitToolTurn(question, prepared.call, binding, source)
            }
            is ToolPreparation.Clarify -> askFor(call, prepared.missingArgument, prepared.question)
            is ToolPreparation.Decline -> CentralTaskEntryResult.Declined(binding.spec.modelName, prepared.message)
        }
    }

    private fun askFor(call: ToolCall.Invoke, missingArgument: String, question: String): CentralTaskEntryResult {
        val arg = call.spec.arg(missingArgument)
        if (arg == null || !arg.required) return CentralTaskEntryResult.Declined(call.spec.modelName, GENERIC_TOOL_FAILURE)
        pending = PendingClarification(call.copy(arguments = call.arguments - missingArgument), missingArgument, now())
        return CentralTaskEntryResult.Clarification(call.spec.modelName, question)
    }

    private fun activePending(): PendingClarification? = pending?.takeIf {
        Duration.between(it.askedAt, now()) <= clarification.timeout
    }

    private fun isCancel(text: String): Boolean = normalizeUtterance(text) in clarification.cancelPhrases

    private fun answerPending(text: String, waiting: PendingClarification? = activePending()): ToolCall.Invoke? {
        if (waiting == null) return null
        val arg = waiting.call.spec.arg(waiting.missingArgument) ?: return null
        val spoken = normalizeUtterance(text)
        if (spoken.isEmpty()) return null
        val raw = when (arg.type) {
            ArgType.TIME_OF_DAY -> SpokenTime.parse(spoken, LocalTime.ofInstant(now(), zone()))
            ArgType.DURATION_SECONDS -> SpokenDuration.parse(spoken)?.toString()
            ArgType.ENUM -> arg.enumValues.firstOrNull { value -> spoken.split(' ').contains(value) }
            ArgType.BOOLEAN -> when (spoken) { "on", "yes", "haan", "han" -> "true"; "off" -> "false"; else -> null }
            ArgType.APP_NAME, ArgType.STRING -> text.trim().takeIf { it.split(Regex("\\s+")).size <= 4 }
            ArgType.INT -> spoken.takeIf { it.matches(Regex("-?\\d+")) }
        } ?: return null
        val value = ArgumentNormalizer.normalize(arg, raw) ?: return null
        return waiting.call.copy(arguments = waiting.call.arguments + (arg.name to value))
    }

    private fun route(question: String): RouteDecision =
        if (question.isBlank()) RouteDecision.Conversation else toolRouter?.route(question) ?: RouteDecision.Conversation

    /** Rules first; then the adopted micro-models; otherwise conversation. */
    private suspend fun fullRoute(question: String): RouteDecision {
        val fast = route(question)
        if (fast !is RouteDecision.Conversation) return fast
        return specialistRoute(question) ?: RouteDecision.Conversation
    }

    private suspend fun specialistRoute(question: String): RouteDecision? {
        if (question.isBlank()) return null
        val router = specialistRouter() ?: return null
        specialistPreview?.let { if (it.router === router && it.text == question) return it.decision }
        val decision = withContext(specialistDispatcher) { router.route(question) }
        specialistPreview = SpecialistPreview(router, question, decision)
        return decision
    }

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
        // When the executor could not confirm Android accepted a side effect, the pipeline reports INCONCLUSIVE
        // without calling the verifier; treat it the same as an inconclusive verification.
        val verified = verification ?: if (executed?.status == ExecutionStatus.SUCCEEDED) {
            VerificationResult(VerificationStatus.INCONCLUSIVE, spec.postcondition, emptyList(), emptySet(), "Side effect not confirmed.")
        } else null
        val reply = when {
            executed != null && verified != null -> replyComposer.compose(spec, executed, verified, isDeviceLocked())
            executed != null -> replyComposer.compose(
                spec, executed,
                VerificationResult(VerificationStatus.NOT_VERIFIED, spec.postcondition, emptyList(), emptySet(), "Execution failed."),
                isDeviceLocked()
            )
            else -> null
        }
        return when {
            result is TaskRunResult.Completed -> CentralTaskEntryResult.Completed(
                task.id, reply ?: GENERIC_TOOL_DONE, emptyList(), result.verification, spec.modelName
            )
            executed?.status == ExecutionStatus.SUCCEEDED && verified?.status == VerificationStatus.INCONCLUSIVE ->
                CentralTaskEntryResult.Requested(task.id, spec.modelName, reply ?: GENERIC_TOOL_REQUESTED)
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
        private const val GENERIC_TOOL_REQUESTED = "I've asked your phone to do that, but I couldn't confirm it."
    }
}
