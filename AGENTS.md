# JARVIS Engineering Agent Contract

This repository is the source of truth for implementation. Follow this contract on every engineering session.

## Mission
Build JARVIS as a useful, reliable, local-first personal AI operating system. Deliver working vertical slices, not placeholder features or architecture theatre. The owner has approved the product direction; routine engineering choices do not require repeated approval.

## Autonomous working loop
1. Inspect this file, `README.md`, `docs/`, Git status/history, build configuration and current implementation before changing anything.
2. Reconcile the implementation plan with the approved JARVIS architecture. Existing code and tests take precedence over assumptions in old progress notes.
3. Select the highest-priority unblocked task and define testable acceptance criteria.
4. Implement the feature end-to-end, including failure, cancellation, permission and recovery paths.
5. Run the strongest available tests/builds. Clearly distinguish real Gradle/Android/Room verification from stub checks or standalone harnesses.
6. Review the diff for privacy, security, lifecycle correctness, Android compatibility, architecture boundaries and scope creep.
7. Update the implementation plan and engineering log with actual outcomes and test evidence.
8. Commit coherent work locally. Never force-push, publish, deploy, add paid services, or perform consequential external actions without explicit authorization.
9. Continue with the next unblocked task while execution capacity remains. On a later run, resume from Git and the progress log; do not ask the owner to type "next" for routine work.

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

## Approval boundaries
Proceed without asking for routine code, tests, refactors, local documentation and local commits. Ask only for material product/privacy/retention decisions, credentials or account access, paid infrastructure, publication/deployment, destructive or irreversible actions, or a blocker with no safe documented alternative.

## Definition of done
Acceptance criteria implemented; tests added and passing in the available environment; failure paths covered; no unauthorized side effects or secret leakage; docs/progress updated; coherent commit created; working tree clean. If an environment prevents a check, mark it NOT VERIFIED rather than implying success.

## Current priority order
1. Selected-document read-only workflow: Android SAF picker and persisted URI grants; PDF/TXT/Markdown extraction; page/section provenance; safe chunking; local FTS retrieval; evidence-grounded answers.
2. Durable recovery/reconciliation for document ingestion and interrupted tasks.
3. Provider-independent model gateway with strict structured-output validation and deterministic fake.
4. Android interaction UI, task timeline, source inspection and approval surfaces.
5. On-device performance benchmark on the target Vivo T3 5G (8 GB RAM / 256 GB); select inference/embedding/speech runtimes from measured latency, memory, battery and thermal data.
6. Push-to-talk voice and multilingual evaluation.
7. Permissioned Android capabilities with exact-action authorization and independent verification.
8. Authenticated laptop device agent and cross-device capability discovery.
9. Model specialization only after consented, privacy-filtered, human-verified evaluation data exists.

## Session continuity
Maintain `docs/ENGINEERING_LOG.md` with date, selected task, changed files, commands run, test outcomes, commit hash and next task. Keep the plan's checkboxes and status aligned with this log. Do not claim to run continuously in the background: work proceeds when an execution session is active or a real persistent runner is configured.
