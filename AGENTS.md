# JARVIS Engineering Agent Contract

This repository is the source of truth for implementation. Follow this contract on every engineering session.

## Mandatory session bootstrap

Before making changes, read:
1. `docs/AI_AGENT_START_HERE.md` — cross-tool, cross-machine handoff and source-of-truth rules.
2. `README.md` — product and repository overview.
3. `docs/IMPLEMENTATION_PLAN.md` — milestone plan and acceptance criteria.
4. The latest dated entry in `docs/ENGINEERING_LOG.md` — actual progress, verification and next task.
5. `docs/LOCAL_MODEL_RUNTIME.md` when touching model inference, conversation or voice.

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

## Approval boundaries

Proceed without asking for routine code, tests, refactors, local documentation and local commits. Ask only for material product/privacy/retention decisions, credentials or account access, paid infrastructure, publication/deployment, destructive or irreversible actions, or a blocker with no safe documented alternative.

## Definition of done

Acceptance criteria implemented; tests added and passing in the available environment; failure paths covered; no unauthorized side effects or secret leakage; docs/progress updated; coherent commit created; working tree clean. If an environment prevents a check, mark it NOT VERIFIED rather than implying success.

## Current priority order

1. **Finish the real Android CI gate:** get `:core:test` and `:app:assembleDebug` passing under JDK 17 / Gradle 8.13 / Android SDK 35; fix actual Kotlin, dependency, LiteRT-LM and Room/KSP errors exposed by CI.
2. **Room correctness:** review generated schemas and add migration tests for every supported database version transition.
3. **Vivo T3 5G validation:** install and exercise the APK; test document URI persistence, retrieval/evidence, user model import, streaming, follow-up context, compaction, reset/cancellation, push-to-talk and offline TTS.
4. **Measured runtime and multilingual evaluation:** benchmark at least two compatible model/backend configurations for load time, TTFT, generation speed, peak memory, battery and thermal behaviour; create a human-reviewed held-out English/Hindi/Hinglish evaluation set.
5. **Android interaction surfaces:** task timeline, source inspection, capability review and explicit approval UI, aligned with existing core contracts.
6. **Bounded specialist capability integration:** model-proposed typed actions routed through the existing task orchestrator, allowlist, exact-action approval, durable journal, recovery/reconciliation and independent postcondition verification.
7. **Authenticated laptop agent:** define pairing, identity and versioned cross-device capability protocol before implementing remote execution.
8. **Model specialization:** only after consented, privacy-filtered, human-verified evaluation data and baseline benchmarks exist.
9. **Wake-word/background audio:** only after foreground voice, interruption, privacy and battery behaviour are stable.

## Session continuity and synchronization

- Maintain `docs/ENGINEERING_LOG.md` with date, selected task, changed files, commands run, exact test outcomes, commit/PR reference and next task.
- Keep `docs/IMPLEMENTATION_PLAN.md` checkboxes/status aligned with the engineering log and current CI evidence.
- Update the private Notion JARVIS project page when durable decisions or milestone status change; include the relevant branch/commit/PR reference. Do not copy source code, secrets or verbose logs into Notion.
- Repository code and tests are authoritative for what exists; fresh CI/device evidence is authoritative for what is verified; Notion is authoritative for approved product intent.
- Do not claim to run continuously in the background: work proceeds when an execution session is active or a real persistent runner is configured.
