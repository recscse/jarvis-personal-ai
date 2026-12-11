package com.jarvis.core.domain

import java.time.Instant

@JvmInline value class TaskId(val value: String)
@JvmInline value class StepId(val value: String)
@JvmInline value class SourceId(val value: String)
@JvmInline value class EvidenceId(val value: String)

enum class TaskStatus {
    RECEIVED, UNDERSTANDING, CONTEXT_GATHERING, PLANNING, PLAN_VALIDATION,
    READY_TO_EXECUTE, RUNNING, SYNTHESIZING,
    COMPLETED_VERIFIED, COMPLETED_WITH_LIMITATIONS,
    AWAITING_USER_INPUT, AWAITING_APPROVAL, BLOCKED, FAILED, CANCELLED
}

enum class StepStatus {
    PENDING, READY, RUNNING, SUCCEEDED_UNVERIFIED, VERIFIED,
    FAILED, SKIPPED, CANCELLED, OUTCOME_UNKNOWN
}

/** Persisted by name; adding a value needs no Room migration. */
enum class StepType { READ_SOURCE, RETRIEVE_PASSAGES, RESEARCH, SYNTHESIZE, VERIFY_CITATIONS, INVOKE_TOOL }

data class Task(
    val id: TaskId,
    val question: String,
    val status: TaskStatus,
    val onlineResearchEnabled: Boolean,
    val createdAt: Instant,
    val updatedAt: Instant
)

data class PlanStep(
    val id: StepId,
    val type: StepType,
    val dependsOn: Set<StepId>,
    val expectedPostcondition: String,
    val status: StepStatus = StepStatus.PENDING
)

data class EvidenceReference(
    val id: EvidenceId,
    val sourceId: SourceId,
    val locator: String,
    val excerptHash: String
)

data class Claim(
    val text: String,
    val evidenceIds: Set<EvidenceId>
)

data class VerificationReport(
    val verified: Boolean,
    val unsupportedClaims: List<String>,
    val unknownEvidenceIds: Set<EvidenceId>
)
