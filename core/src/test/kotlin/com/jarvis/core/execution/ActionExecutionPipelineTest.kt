package com.jarvis.core.execution

import com.jarvis.core.domain.*
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ActionExecutionPipelineTest {
    private val manifest = CapabilityManifest(
        id = CapabilityId("documents.read"), version = 1,
        description = "Read selected document", risk = CapabilityRisk.PRIVATE_READ,
        sideEffectClass = SideEffectClass.NONE, requiresApproval = false,
        allowedArgumentNames = setOf("uri")
    )
    private val proposal = ActionProposal(
        TaskId("task-1"), "plan-1", StepId("step-1"), manifest.id, 1,
        "selected-document", mapOf("uri" to "content://picked/document"),
        "Read the user-selected document", "Document text is extracted"
    )

    @Test fun rejectsUnregisteredCapabilityBeforeExecution() = runSuspend {
        var executed = false
        val pipeline = pipeline(registry = CapabilityRegistry { null }, executor = CapabilityExecutor { _, _, _ ->
            executed = true
            success()
        })
        val result = pipeline.run(proposal)
        assertIs<ActionPipelineResult.Rejected>(result)
        assertTrue(!executed)
    }

    @Test fun requiresExactActionApproval() = runSuspend {
        var executed = false
        val pipeline = pipeline(
            policyStatus = AuthorizationStatus.NEEDS_APPROVAL,
            approved = false,
            executor = CapabilityExecutor { _, _, _ -> executed = true; success() }
        )
        val result = pipeline.run(proposal)
        assertIs<ActionPipelineResult.AwaitingApproval>(result)
        assertTrue(!executed)
    }

    @Test fun rejectsStaleCapabilityVersion() = runSuspend {
        val pipeline = pipeline()
        val result = pipeline.run(proposal.copy(capabilityVersion = 0))
        assertIs<ActionPipelineResult.Rejected>(result)
    }

    @Test fun externalSideEffectAlwaysRequiresApprovalEvenIfManifestOmitsIt() = runSuspend {
        var executed = false
        val external = manifest.copy(sideEffectClass = SideEffectClass.EXTERNAL, requiresApproval = false)
        val pipeline = pipeline(
            registry = CapabilityRegistry { external },
            executor = CapabilityExecutor { _, _, _ -> executed = true; success() }
        )
        val result = pipeline.run(proposal)
        assertIs<ActionPipelineResult.AwaitingApproval>(result)
        assertTrue(!executed)
    }

    @Test fun executorSuccessDoesNotOverrideFailedVerification() = runSuspend {
        val pipeline = pipeline(verification = VerificationStatus.NOT_VERIFIED)
        val result = pipeline.run(proposal)
        assertIs<ActionPipelineResult.Finished>(result)
        assertEquals(VerificationStatus.NOT_VERIFIED, result.verification.status)
    }

    private fun pipeline(
        registry: CapabilityRegistry = CapabilityRegistry { manifest },
        policyStatus: AuthorizationStatus = AuthorizationStatus.ALLOW,
        approved: Boolean = false,
        executor: CapabilityExecutor = CapabilityExecutor { _, _, _ -> success() },
        verification: VerificationStatus = VerificationStatus.VERIFIED
    ) = ActionExecutionPipeline(
        registry = registry,
        policy = ActionPolicy { _, _, digest -> AuthorizationDecision(policyStatus, digest, "test-v1", "Test policy") },
        approvalGate = ApprovalGate { _, _ -> approved },
        executor = executor,
        verifier = PostconditionVerifier { action, _ ->
            VerificationResult(verification, action.expectedPostcondition, listOf("test observation"), emptySet(), "test verifier")
        },
        journal = object : ExecutionJournal {
            override suspend fun beforeDispatch(proposal: ActionProposal, actionDigest: String) = Unit
            override suspend fun recordResult(proposal: ActionProposal, manifest: CapabilityManifest, actionDigest: String, result: ExecutionResult) = Unit
        }
    )

    private fun success() = ExecutionResult(ExecutionId("exec-1"), ExecutionStatus.SUCCEEDED, SideEffectState.NOT_STARTED)

    private fun <T> runSuspend(block: suspend () -> T): T {
        var value: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { value = result }
        })
        return checkNotNull(value).getOrThrow()
    }
}
