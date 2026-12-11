# JARVIS Engineering Agent Contract

This repository is the source of truth for implementation. Follow this contract on every engineering session.

## Mandatory session bootstrap

Before making changes, read:
1. `docs/AI_AGENT_START_HERE.md` — cross-tool, cross-machine handoff and source-of-truth rules.
2. `README.md` — product and repository overview.
3. `docs/IMPLEMENTATION_PLAN.md` — milestone plan and acceptance criteria.
4. The latest dated entry in `docs/ENGINEERING_LOG.md` — actual progress, verification and next task.
5. `docs/ARCHITECTURE.md` — target system design and Built/Partial/Planned status of every component.
6. `docs/DECISIONS.md` — decided and **pending** owner decisions. Never implement anything that depends on a pending decision.
7. `docs/LOCAL_MODEL_RUNTIME.md` when touching model inference, conversation or voice; `docs/MODEL_TRAINING.md` when touching model selection, tool schemas, evaluation or voice models.
8. `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` before claiming anything works on the phone.
9. `docs/SPECIALIST_MODELS_SPEC.md` when touching tools/capabilities, turn routing, phone-control or phone-info features, or the owner-trained micro-models.

When the Notion connector is available, read the private JARVIS project page: https://app.notion.com/430f64d7cc6281aab534e226cae23687. Do not depend on chat history or ask the owner to repeat context. If Notion is unavailable, continue from the repository handoff.

Use GitHub/Notion integrations or Git CLI/`gh` for repository, PR, CI and Notion work. Do not use TinyFish for routine repository, GitHub or Notion operations.

## Mission

Build JARVIS as a useful, reliable, local-first personal AI operating system. Deliver working vertical slices, not placeholder features or architecture theatre. The owner has approved the product direction; routine engineering choices do not require repeated approval.

## Autonomous working loop

1. Inspect this contract, the handoff documents, Git status/history, build configuration and the relevant implementation before changing anything.
2. Reconcile the implementation plan with the approved JARVIS architecture. Existing code/tests establish implementation; fresh build/CI/device evidence establishes verification; Notion establishes durable product intent.
3. Check the current branch, `origin/main`, open PRs and latest CI state. Never assume an open PR is merged or that a prior CI run reflects the current commit.
4. Select the highest-priority unblocked task and define testable acceptance criteria.
5. Implement the feature end-to-end, including failure, cancellation, permission and recovery paths.
6. Run the strongest available tests/builds. Clearly distinguish real Gradle/Android/Room verification from stub checks or standalone harnesses.
7. Review the diff for privacy, security, lifecycle correctness, Android compatibility, architecture boundaries and scope creep.
8. Update the implementation plan and engineering log with actual outcomes and test evidence. Update the private Notion project summary for durable milestone/status changes.
9. Commit coherent work on a focused branch. Never force-push, merge, publish, deploy, add paid services or perform consequential external actions without explicit authorization.
10. Continue with the next unblocked task while execution capacity remains. On a later run, resume from Git, the latest CI state and the progress log; do not ask the owner to type "next" for routine work.

## Product invariants

- Android-first and local-first. The phone initially hosts orchestration, task state and personal context.
- Kotlin/Android for device integration; platform-independent Kotlin for cognitive core.
- One central orchestrator owns a task. Specialist workers have bounded inputs, tools, budgets and outputs.
- Model output is untrusted data/proposals. Deterministic policy controls capabilities, authorization, approvals, execution and verification.
- No success state without independent postcondition evidence.
- Persist state around side effects. Never blindly replay an action whose outcome is unknown.
- Access only user-selected documents and explicitly granted capabilities. No broad storage scanning or invasive Accessibility automation.
- Never persist OTPs, credentials, tokens or secrets in memory, logs, analytics or training data.
- Cloud use and external research must be explicit, optional and privacy-reviewed.
- No license choice without maintainer confirmation.
- Configuration over hardcoding: model, backend, sampling, persona, limits, retrieval sizes and tool availability are validated configuration with defaults, not inline constants. The tool list shown to a model is generated from capability manifests. No credentials, model URLs, device IDs or personal data in source.
- Performance and diagnostic logs contain numbers and identifiers only, never prompts, responses, documents or personal content.

## Approval boundaries

Proceed without asking for routine code, tests, refactors, local documentation and local commits. Ask only for material product/privacy/retention decisions, credentials or account access, paid infrastructure, publication/deployment, destructive or irreversible actions, or a blocker with no safe documented alternative.

## Definition of done

Acceptance criteria implemented; tests added and passing in the available environment; failure paths covered; no unauthorized side effects or secret leakage; docs/progress updated; coherent commit created; working tree clean. If an environment prevents a check, mark it NOT VERIFIED rather than implying success.

## Current priority order

The Android CI gate is implemented and has passed on the merged main commit (run 48513517294). Do not keep it as the next product milestone. Room/device hardening remains required, but it must proceed alongside delivery of the actual assistant experience rather than blocking it.

1. **Central task entry (active feature branch):** route both text and push-to-talk voice through one durable task entry point. Reuse `TaskOrchestrator`, `PipelineStepRunner`, `ActionExecutionPipeline`, `RoomTaskRepository` and `RoomExecutionJournal`. The current slice journals local conversational response generation; it does not grant model tool access or claim phone actions.
2. **Structured intent and planning:** add model-backed, schema-validated intent understanding and bounded plan generation. The build order for tools, routing and the owner-trained phone micro-models is specified in `docs/SPECIALIST_MODELS_SPEC.md` §11 (P1 tool contract → P2 phone-info tools + rule router → P3 phone-control tools → P4–P6 micro-models). Distinguish conversation, knowledge/research and actionable goals; preserve clarification when intent or required arguments are uncertain.
3. **First real capability vertical slice:** implement one useful, low-risk registered capability end-to-end (prefer selected-document search/inspection or another already-supported local operation). Include manifest, typed arguments, authorization, execution journal, safe cancellation/recovery, independent postcondition verification and visible task progress.
4. **Voice interaction completion:** connect voice and text to the same task lifecycle; add turn status, clarification, interruption/cancellation and spoken verified outcomes. Test English, Hindi and Hinglish on the target device. Keep push-to-talk as the initial activation mode.
5. **Android device validation and Room correctness:** install on Vivo T3 5G; verify model import/inference, ASR/TTS, lifecycle, document permissions and task persistence. Add Room schema/migration tests for every supported version transition.
6. **Personal knowledge and research workflows:** unify imported-document retrieval, evidence-grounded synthesis and explicitly requested online research through the same task orchestration contracts.
7. **Memory and multi-turn task continuation:** add scoped working, episodic, semantic and procedural memory with consent, inspection and retention controls. Do not persist secrets or transient sensitive content.
8. **Bounded specialist runtime:** introduce research, document, planning/productivity and software-engineering specialists only when a task benefits from delegation. One central orchestrator owns the task; workers have explicit contracts, budgets and provenance.
9. **Authenticated laptop device agent:** implement pairing, identity, revocation and a versioned capability protocol; start with approved read-only workspaces before write operations.
10. **Model evaluation and specialization:** benchmark candidate local models and task-specific tool-use quality; fine-tune only after a human-reviewed, privacy-filtered held-out evaluation suite exists.
11. **Wake-word/background audio and optional hosting:** defer until foreground voice is reliable. Add optional home-server/cloud hosting only through the existing portable contracts and explicit privacy controls.

At every milestone, prioritize a complete working vertical slice over isolated infrastructure or placeholder abstractions. Continue to fix real bugs discovered during device testing without changing the approved architecture casually.

## Session continuity and synchronization

- Maintain `docs/ENGINEERING_LOG.md` with date, selected task, changed files, commands run, exact test outcomes, commit/PR reference and next task.
- Keep `docs/IMPLEMENTATION_PLAN.md` checkboxes/status aligned with the engineering log and current CI evidence.
- Update the private Notion JARVIS project page when durable decisions or milestone status change; include the relevant branch/commit/PR reference. Do not copy source code, secrets or verbose logs into Notion.
- Repository code and tests are authoritative for what exists; fresh CI/device evidence is authoritative for what is verified; Notion is authoritative for approved product intent.
- Do not claim to run continuously in the background: work proceeds when an execution session is active or a real persistent runner is configured.
