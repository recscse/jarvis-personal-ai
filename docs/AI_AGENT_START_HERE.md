# JARVIS — AI coding agent start here

This file is the handoff contract for a coding assistant opening a fresh clone, a new machine or a new chat. The goal is to resume useful engineering work without asking the owner to reconstruct prior conversations.

## Read these sources first

1. `AGENTS.md` — mandatory engineering contract, product invariants, approval boundaries and definition of done.
2. `README.md` — product purpose, current implementation and repository map.
3. `docs/IMPLEMENTATION_PLAN.md` — milestone sequence, acceptance criteria and outstanding work.
4. The latest dated entry in `docs/ENGINEERING_LOG.md` — what actually changed, what was verified and the next task.
5. `docs/ARCHITECTURE.md` — target design of the complete assistant, with Built/Partial/Planned status.
6. `docs/DECISIONS.md` — decided and pending owner decisions.
7. `docs/LOCAL_MODEL_RUNTIME.md` — model/runtime and conversation-context constraints when touching inference or voice.
8. `docs/MODEL_TRAINING.md` — how owner-trained models are built, formatted, evaluated and deployed.
9. `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` — CI gate, device test protocol and benchmark records.

Do not use the chat transcript, a prior assistant's summary or an old task description as the project source of truth. This repository and the linked private Notion project page are the durable handoff.

## Canonical project context

- Notion JARVIS project home: https://app.notion.com/430f64d7cc6281aab534e226cae23687
- GitHub repository: https://github.com/recscse/jarvis-personal-ai
- Product decisions, long-range architecture and milestone intent: Notion JARVIS project home and its linked architecture material.
- Implementation, source code, tests, build configuration and exact verification evidence: this Git repository.
- Execution plan and engineering history: `docs/IMPLEMENTATION_PLAN.md` and `docs/ENGINEERING_LOG.md`.

If Notion is unavailable to the coding tool, continue from the repository. Do not block routine work or ask the owner to paste context. Record any product decision that genuinely needs owner input as a clearly scoped question; do not invent the answer.

## Required session-start procedure

Run these commands before editing:

```bash
git status --short --branch
git log -8 --oneline --decorate
git remote -v
git fetch --all --prune
```

Then:

1. Read the repository documents listed above.
2. Inspect the actual source, tests and build files related to the next task. Search for existing implementations before creating new abstractions.
3. Check the current branch and compare it with `origin/main`. Do not assume the checked-out branch is current or that a pull request has been merged.
4. If GitHub integration or `gh` is available, inspect open JARVIS PRs and the latest CI run for the active branch. Use GitHub's connector or Git CLI/`gh` for GitHub operations. **Do not use TinyFish for routine repository, PR, CI or Notion work.**
5. Fetch the Notion JARVIS project page when the Notion connector is available. Reconcile its status with the latest repository log and GitHub state. Treat old progress paragraphs as historical if a newer dated entry supersedes them.
6. Select the highest-priority unblocked milestone from the implementation plan. Continue without asking the owner to restate context or type "next" for routine engineering.

Never run destructive Git commands such as `reset --hard`, force-push, or branch deletion to make the workspace look clean. Inspect and preserve user changes.

## Source-of-truth and synchronization rules

| Information | Authoritative location | Required update |
|---|---|---|
| Product vision, approved boundaries and durable decisions | Private Notion JARVIS project page | Update when a durable decision or milestone status changes |
| Source code, tests, dependency versions, build and CI configuration | GitHub repository | Commit on a focused feature branch and raise/update a PR when authorized |
| Detailed implementation plan and acceptance checklist | `docs/IMPLEMENTATION_PLAN.md` | Keep status and next work aligned with evidence |
| Actual work, changed files, commands, test output, commit and next task | `docs/ENGINEERING_LOG.md` | Add a dated entry for each meaningful implementation session |
| Agent operating rules | `AGENTS.md` | Change only when the durable engineering contract changes |

When a milestone changes, update the repository plan/log and Notion project summary in the same work session. Include the GitHub branch, commit or PR URL where relevant. Do not copy source code or large logs into Notion. Notion is private by default; do not share or change permissions.

If sources conflict:
- Existing code and executable tests establish what is implemented.
- Fresh build/CI/device evidence establishes what is verified.
- Notion establishes approved product intent and durable decisions.
- The latest dated engineering-log entry explains the latest implementation state.
- Never silently rewrite product scope to make a stale status look consistent.

## Current project baseline — 2026-12-10 (evening)

This is a dated snapshot, not a substitute for checking live GitHub status:

- Android-first, local-first personal AI; Kotlin Android app (`app/`) and platform-independent Kotlin cognitive core (`core/`).
- Built in source: task lifecycle and orchestrator, typed capability/action contracts, policy/approval boundary, durable execution journal, central task entry for text and voice, document ingestion/FTS retrieval/evidence verification, push-to-talk on-device voice with offline TTS, LiteRT-LM local conversation with bounded context.
- PRs #1–#5 are merged to `main`. Android CI on `main` passes: core JUnit tests, debug APK build and Room migration instrumentation tests on an emulator (JDK 21, Gradle wrapper 8.14.3).
- First device install on the target phone (vivo V2334, MediaTek MT6886, Android 16): app launches; edge-to-edge layout fixed. Model load, inference, voice turns and performance are being measured — see the device record in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`; anything not recorded there is NOT VERIFIED.
- No phone side-effecting capabilities are enabled for the model. Model output is untrusted; deterministic policy, exact-action approval and independent postcondition verification remain mandatory.
- Pending owner decision D-004 (OTP access) blocks SMS/notification reading and OTP features.
- 2026-12-11: opt-in "Hey JARVIS" wake word added on branch `feat/wake-word-foreground-service` (on-device recogniser loop in a visible microphone foreground service); device verification pending. Pending owner decision D-009 blocks adding any low-power wake-word model or dependency.

## Build and verification environment

Repository toolchain target:

- JDK 21 (decision D-001)
- Gradle 8.14.3 through the committed wrapper (`./gradlew`)
- Android SDK platform 35 and build-tools 35.0.0
- Android Gradle Plugin 8.13.0
- Kotlin 2.3.0
- KSP 2.3.4
- LiteRT-LM Android 0.18.0

Always build with the committed Gradle wrapper. Do not silently substitute a different Gradle/Kotlin/AGP/JDK version; change versions only as a deliberate, recorded decision.

Run:

```bash
./gradlew --no-daemon :core:test
./gradlew --no-daemon :app:assembleDebug
./gradlew --no-daemon :app:assembleDebugAndroidTest   # compiles Room migration tests
```

The Android CI workflow runs these tasks and executes the Room migration tests on an emulator. A passing core task does not prove Android compilation; a passing APK build does not prove physical-device inference or performance. Keep those verification levels separate.

## Product and security invariants

- Android-first and local-first. The phone initially hosts orchestration, task state and personal context.
- One central orchestrator owns each task; specialist workers have bounded inputs, tools, budgets and outputs.
- Model output is untrusted data or a proposal, never executable authority.
- Deterministic policy enforces capability allowlists, exact-action authorization, approvals and postcondition verification.
- Persist state before side effects. Never blindly replay an action with an unknown outcome.
- Read only user-selected documents and explicitly granted capabilities. No broad storage scans or invasive Accessibility automation.
- Never persist credentials, OTPs, tokens or secrets in memory, logs, analytics or training data.
- No cloud inference, paid services, model downloads, external integrations or deployment without explicit approval and privacy review.
- No license choice without maintainer confirmation.
- No task is reported successful without independent evidence.

## Work loop and handoff

For each task:

1. State the exact milestone and acceptance criteria in the engineering log or implementation plan.
2. Add/adjust tests before behavior changes; reproduce bugs with a failing test when feasible.
3. Implement a complete, bounded vertical slice, including failure, cancellation, permission and recovery paths.
4. Run the strongest available tests/builds and record exact commands and outcomes.
5. Inspect the diff for security, privacy, lifecycle, architecture boundaries and unrelated changes.
6. Update `README.md`, implementation plan and engineering log only when their information changes.
7. Update the Notion project summary/status for durable progress, decisions and blockers.
8. Commit on a focused feature branch. Do not merge PRs, publish releases, deploy, force-push or make consequential external changes without explicit authorization.
9. End with the next concrete task and any verification blocker so another assistant can continue immediately.

Routine code, tests, refactors and repository documentation are authorized by an implementation request. Ask only when a material product/privacy/retention decision, credential/account access, paid infrastructure, destructive action or irreversible external action is genuinely required.
