package com.jarvis.core.orchestration

import com.jarvis.core.conversation.ConversationOrchestrator
import com.jarvis.core.conversation.ConversationTurnResult
import com.jarvis.core.domain.*
import com.jarvis.core.execution.*
import com.jarvis.core.ports.TaskRepository
import java.time.Instant
import java.util.UUID

sealed interface CentralTaskEntryResult {
    data class Completed(
        val taskId: TaskId,
        val answer: String,
        val evidence: List<com.jarvis.core.conversation.ConversationEvidence>,
        val verification: VerificationResult
    ) : CentralTaskEntryResult

    data class NotCompleted(
        val taskId: TaskId,
        val result: TaskRunResult,
        val message: String
    ) : CentralTaskEntryResult
}

/**
 * The single entry point for a user turn.
 *
 * A conversational turn is a durable, one-step task. The existing task orchestrator owns its
 * lifecycle; the action pipeline invokes only the registered local conversation capability.
 * This does not grant the model access to tools or Android side effects.
 */
class CentralTaskEntry(
    private val repository: TaskRepository,
    private val journal: ExecutionJournal,
    private val conversation: ConversationOrchestrator,
    private val now: () -> Instant = Instant::now,
    private val newId: () -> String = { UUID.randomUUID().toString() }
) {
    suspend fun submit(
        message: String,
        onPartial: (String) -> Unit = {}
    ): CentralTaskEntryResult {
        val question = message.trim()
        require(question.isNotBlank()) { "Message cannot be blank." }
        require(question.length <= MAX_MESSAGE_CHARACTERS) { "Message is too long." }

        val taskId = TaskId(newId())
        val timestamp = now()
        val task = Task(
            id = taskId,
            question = question,
            status = TaskStatus.RECEIVED,
            onlineResearchEnabled = false,
            createdAt = timestamp,
            updatedAt = timestamp
        )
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

        val pipeline = ActionExecutionPipeline(
            registry = CapabilityRegistry { requested -> manifest.takeIf { requested == capabilityId } },
            policy = ActionPolicy { _, _, digest ->
                AuthorizationDecision(
                    status = AuthorizationStatus.ALLOW,
                    actionDigest = digest,
                    policyVersion = "local-conversation-v1",
                    reason = "Local model generation has no external side effect."
                )
            },
            approvalGate = ApprovalGate { _, _ -> false },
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
            journal = journal
        )

        val taskOrchestrator = TaskOrchestrator(
            repository = repository,
            planner = TaskPlanner { current ->
                Plan(
                    id = "${current.id.value}-conversation-v1",
                    taskId = current.id,
                    version = 1,
                    objective = "Understand the user's turn and generate a local conversational response.",
                    steps = listOf(
                        PlanStep(
                            id = StepId("generate-response"),
                            type = StepType.SYNTHESIZE,
                            dependsOn = emptySet(),
                            expectedPostcondition = "A non-empty local conversational response has been generated."
                        )
                    ),
                    expectedFinalOutcome = "A response is available to return to the user.",
                    stopConditions = setOf("Stop if the local model is unavailable or response generation fails.")
                )
            },
            stepRunner = PipelineStepRunner(
                repository = repository,
                proposalFactory = ActionProposalFactory { current, plan, step ->
                    ActionProposal(
                        taskId = current.id,
                        planId = plan.id,
                        stepId = step.id,
                        capabilityId = capabilityId,
                        capabilityVersion = manifest.version,
                        target = "local-model",
                        arguments = mapOf("message" to current.question),
                        rationale = "Generate the response for the current user turn.",
                        expectedPostcondition = step.expectedPostcondition
                    )
                },
                pipeline = pipeline,
                reconciler = StepReconciler { _, plan, step ->
                    when (step.status) {
                        StepStatus.RUNNING -> {
                            repository.transitionStep(
                                plan.id, step.id, StepStatus.RUNNING, StepStatus.OUTCOME_UNKNOWN
                            )
                            StepRunResult.OutcomeUnknown(
                                "Response generation was interrupted before its result was durably recorded. Submit a new turn; the previous attempt was not replayed."
                            )
                        }
                        StepStatus.SUCCEEDED_UNVERIFIED -> {
                            repository.transitionStep(
                                plan.id, step.id, StepStatus.SUCCEEDED_UNVERIFIED, StepStatus.OUTCOME_UNKNOWN
                            )
                            StepRunResult.OutcomeUnknown(
                                "A response was generated but its postcondition was not durably verified before interruption. Submit a new turn; the previous attempt was not replayed."
                            )
                        }
                        else -> StepRunResult.Blocked(
                            "The previous response-generation outcome requires reconciliation. It was not replayed automatically."
                        )
                    }
                }
            ),
            finalVerifier = FinalOutcomeVerifier { _, plan ->
                val response = generated
                val stepVerified = plan.steps.singleOrNull()?.status == StepStatus.VERIFIED
                val valid = stepVerified && !response?.answer.isNullOrBlank()
                VerificationResult(
                    status = if (valid) VerificationStatus.VERIFIED else VerificationStatus.NOT_VERIFIED,
                    expectedPostcondition = plan.expectedFinalOutcome,
                    observedFacts = if (valid) listOf("The response-generation step is durably VERIFIED.") else emptyList(),
                    evidenceIds = emptySet(),
                    explanation = if (valid) {
                        "Response generation completed; factual accuracy remains a separate evaluation."
                    } else {
                        "The response-generation postcondition was not established."
                    }
                )
            }
        )

        return when (val result = taskOrchestrator.start(task)) {
            is TaskRunResult.Completed -> {
                val response = generated
                if (response == null || response.answer.isBlank()) {
                    CentralTaskEntryResult.NotCompleted(taskId, TaskRunResult.Failed("Verified response was not available to the caller."), "JARVIS could not retrieve the completed response.")
                } else {
                    CentralTaskEntryResult.Completed(taskId, response.answer, response.evidence, result.verification)
                }
            }
            is TaskRunResult.AlreadyCompleted ->
                CentralTaskEntryResult.NotCompleted(taskId, result, "The task was already completed; its response is not available in this active session.")
            is TaskRunResult.CompletedWithLimitations ->
                CentralTaskEntryResult.NotCompleted(taskId, result, result.verification.explanation)
            is TaskRunResult.AwaitingApproval ->
                CentralTaskEntryResult.NotCompleted(taskId, result, result.reason)
            is TaskRunResult.Blocked ->
                CentralTaskEntryResult.NotCompleted(taskId, result, result.reason)
            is TaskRunResult.Failed ->
                CentralTaskEntryResult.NotCompleted(taskId, result, result.reason)
        }
    }

    companion object {
        const val MAX_MESSAGE_CHARACTERS = 2_000
        const val CAPABILITY_ID = "conversation.generate_response"
    }
}
