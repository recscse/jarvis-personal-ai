package com.jarvis.core.execution

import com.jarvis.core.domain.*
import java.security.MessageDigest

fun interface CapabilityRegistry {
    fun find(id: CapabilityId): CapabilityManifest?
}

fun interface ActionPolicy {
    suspend fun authorize(proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String): AuthorizationDecision
}

fun interface ApprovalGate {
    /** Approval must be bound to the exact digest, not merely to a capability or task. */
    suspend fun isApproved(taskId: TaskId, actionDigest: String): Boolean
}

fun interface ActionArgumentValidator {
    fun validate(proposal: ActionProposal, manifest: CapabilityManifest): List<String>
}

class DeclaredArgumentValidator : ActionArgumentValidator {
    override fun validate(proposal: ActionProposal, manifest: CapabilityManifest): List<String> {
        val errors = mutableListOf<String>()
        val unexpected = proposal.arguments.keys - manifest.allowedArgumentNames
        unexpected.forEach { errors += "Argument is not declared by capability: $it." }
        val missing = manifest.requiredArgumentNames - proposal.arguments.keys
        missing.forEach { errors += "Required capability argument is missing: $it." }
        if (!manifest.allowedArgumentNames.containsAll(manifest.requiredArgumentNames)) {
            errors += "Capability manifest has required arguments outside its allowed argument set."
        }
        if (proposal.arguments.keys.any { it.isBlank() }) errors += "Argument names must not be blank."
        return errors
    }
}

fun interface CapabilityExecutor {
    suspend fun execute(proposal: ActionProposal, manifest: CapabilityManifest, idempotencyKey: String): ExecutionResult
}

fun interface PostconditionVerifier {
    suspend fun verify(proposal: ActionProposal, result: ExecutionResult): VerificationResult
}

interface ExecutionJournal {
    /** Must durably mark the step RUNNING before any external capability is invoked. */
    suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String)

    /** Must durably record the executor outcome and reconcile the step status atomically. */
    suspend fun recordResult(proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String, result: ExecutionResult)
}

sealed interface ActionPipelineResult {
    data class Rejected(val reason: String) : ActionPipelineResult
    data class AwaitingApproval(val digest: String, val reason: String) : ActionPipelineResult
    data class Finished(val execution: ExecutionResult, val verification: VerificationResult) : ActionPipelineResult
}

/**
 * Deterministic safety boundary between model-generated proposals and real capabilities.
 * It never treats executor success as task success; a postcondition must be verified.
 */
class ActionExecutionPipeline(
    private val registry: CapabilityRegistry,
    private val argumentValidator: ActionArgumentValidator = DeclaredArgumentValidator(),
    private val policy: ActionPolicy,
    private val approvalGate: ApprovalGate,
    private val executor: CapabilityExecutor,
    private val verifier: PostconditionVerifier,
    private val journal: ExecutionJournal,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis
) {
    suspend fun run(proposal: ActionProposal): ActionPipelineResult {
        // Snapshot caller-owned collections so the approved digest and executed arguments cannot diverge.
        val action = proposal.copy(arguments = proposal.arguments.toMap())
        val manifest = registry.find(action.capabilityId)
            ?: return ActionPipelineResult.Rejected("Capability is not registered.")
        if (manifest.id != action.capabilityId) return ActionPipelineResult.Rejected("Registry returned a mismatched capability.")
        if (!manifest.enabled) return ActionPipelineResult.Rejected("Capability is disabled.")
        if (manifest.version < 1 || manifest.id.value.isBlank()) {
            return ActionPipelineResult.Rejected("Capability manifest is invalid.")
        }
        if (action.capabilityVersion != manifest.version) {
            return ActionPipelineResult.Rejected("Capability version changed; create a new proposal.")
        }
        if (action.taskId.value.isBlank() || action.planId.isBlank() || action.stepId.value.isBlank() ||
            action.target.isBlank() || action.expectedPostcondition.isBlank()) {
            return ActionPipelineResult.Rejected("Task, plan, step, target and expected postcondition are required.")
        }
        val invalidArguments = argumentValidator.validate(action, manifest)
        if (invalidArguments.isNotEmpty()) return ActionPipelineResult.Rejected(invalidArguments.joinToString(" "))

        val digest = digest(action, manifest)
        val decision = policy.authorize(action, manifest, digest)
        if (decision.policyVersion.isBlank()) {
            return ActionPipelineResult.Rejected("Policy decision is missing its policy version.")
        }
        if (decision.actionDigest != digest) {
            return ActionPipelineResult.Rejected("Policy decision is not bound to this exact action.")
        }
        if (decision.expiresAtEpochMillis != null && decision.expiresAtEpochMillis <= nowEpochMillis()) {
            return ActionPipelineResult.Rejected("Authorization decision expired; request a fresh decision.")
        }
        when (decision.status) {
            AuthorizationStatus.DENY -> return ActionPipelineResult.Rejected(decision.reason)
            AuthorizationStatus.NEEDS_APPROVAL -> {
                if (!approvalGate.isApproved(action.taskId, digest)) {
                    return ActionPipelineResult.AwaitingApproval(digest, decision.reason)
                }
            }
            AuthorizationStatus.ALLOW -> Unit
        }
        val mandatoryApproval = manifest.requiresApproval ||
            manifest.sideEffectClass == SideEffectClass.EXTERNAL ||
            manifest.sideEffectClass == SideEffectClass.HIGH_IMPACT ||
            manifest.risk == CapabilityRisk.EXTERNAL_SIDE_EFFECT ||
            manifest.risk == CapabilityRisk.HIGH_IMPACT
        if (mandatoryApproval && !approvalGate.isApproved(action.taskId, digest)) {
            return ActionPipelineResult.AwaitingApproval(digest, "This capability requires explicit approval.")
        }
        if (decision.expiresAtEpochMillis != null && decision.expiresAtEpochMillis <= nowEpochMillis()) {
            return ActionPipelineResult.Rejected("Authorization expired while approval was being resolved.")
        }

        // Persist RUNNING before dispatch. If the process dies after this point, recovery must
        // reconcile the capability's postcondition instead of blindly replaying the action.
        journal.beforeDispatch(action, digest)
        // The idempotency key is stable for the same task step and exact action.
        val result = executor.execute(action, manifest, "${action.taskId.value}:${action.stepId.value}:$digest")
        journal.recordResult(action, manifest, digest, result)
        val sideEffectNotConfirmed = manifest.sideEffectClass != SideEffectClass.NONE &&
            result.sideEffectState != SideEffectState.CONFIRMED
        if (result.status != ExecutionStatus.SUCCEEDED ||
            result.sideEffectState == SideEffectState.UNKNOWN || sideEffectNotConfirmed) {
            val inconclusive = VerificationResult(
                status = VerificationStatus.INCONCLUSIVE,
                expectedPostcondition = action.expectedPostcondition,
                observedFacts = emptyList(),
                evidenceIds = emptySet(),
                explanation = result.errorCode ?: "Execution or its side effect was not confirmed; reconcile before retrying."
            )
            return ActionPipelineResult.Finished(result, inconclusive)
        }
        return ActionPipelineResult.Finished(result, verifier.verify(action, result))
    }

    private fun digest(proposal: ActionProposal, manifest: CapabilityManifest): String {
        val canonical = buildString {
            fun field(value: String) { append(value.length).append(':').append(value) }
            field(proposal.taskId.value)
            field(proposal.planId)
            field(proposal.stepId.value)
            field(proposal.capabilityId.value)
            field(proposal.capabilityVersion.toString())
            field(proposal.target)
            field(proposal.arguments.size.toString())
            proposal.arguments.toSortedMap().forEach { (key, value) ->
                field(key)
                field(value)
            }
            field(proposal.expectedPostcondition)
            field(manifest.risk.name)
            field(manifest.sideEffectClass.name)
            field(manifest.requiresApproval.toString())
            field(manifest.enabled.toString())
            field(manifest.allowedArgumentNames.size.toString())
            manifest.allowedArgumentNames.sorted().forEach(::field)
            field(manifest.requiredArgumentNames.size.toString())
            manifest.requiredArgumentNames.sorted().forEach(::field)
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
