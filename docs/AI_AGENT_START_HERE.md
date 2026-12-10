# JARVIS — AI coding agent start here

This file is the handoff contract for a coding assistant opening a fresh clone, a new machine or a new chat. The goal is to resume useful engineering work without asking the owner to reconstruct prior conversations.

## Read these sources first

1. `AGENTS.md` — mandatory engineering contract, product invariants, approval boundaries and definition of done.
2. `README.md` — product purpose, current implementation and repository map.
3. `docs/IMPLEMENTATION_PLAN.md` — milestone sequence, acceptance criteria and outstanding work.
4. The latest dated entry in `docs/ENGINEERING_LOG.md` — what actually changed, what was verified and the next task.
5. `docs/LOCAL_MODEL_RUNTIME.md` — model/runtime and conversation-context constraints when touching inference or voice.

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

1. Read the five repository documents listed above.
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

## Current project baseline — 2026-12-10

This is a dated snapshot, not a substitute for checking live GitHub status:

- Android-first, local-first personal AI operating system; Kotlin Android app and platform-independent Kotlin cognitive core.
- The core task lifecycle, typed capability/action contracts, policy/approval boundary, durable execution journal, document ingestion/retrieval/evidence workflow, push-to-talk source path, LiteRT-LM local conversational adapter and bounded conversation context are present in source.
- Conversation context compaction uses an injectable UTF-8-based estimate because the adapter does not yet expose a verified model tokenizer/context limit. Do not describe the estimate as exact.
- PR #1 delivered the local conversational runtime/context-compaction implementation to `main`.
- PR #3 adds hosted Android CI and a device acceptance protocol. It is intentionally separate from `main` until the owner merges it. Always inspect the live PR and latest run; CI has exposed actual Kotlin compiler issues that must be fixed rather than hidden by the local reflection harness.
- Local Kotlin compilation and 85 core test methods in a reflection harness have passed historically. That is not a Gradle/JUnit result.
- Android Gradle APK compilation, actual LiteRT-LM AAR integration, Room/KSP/schema/migration correctness, physical inference, voice runtime and Vivo T3 5G performance are not verified until fresh hosted/device evidence says otherwise.
- No phone side-effecting capabilities are enabled for the conversational model. Model output is untrusted; deterministic policy, exact-action approval and independent postcondition verification remain mandatory.

## Build and verification environment

Repository toolchain target:

- JDK 17
- Gradle 8.13
- Android SDK platform 35 and build-tools 35.0.0
- Android Gradle Plugin 8.13.0
- Kotlin 2.3.0
- KSP 2.3.4
- LiteRT-LM Android 0.18.0

The repository currently has no committed Gradle wrapper. Until a wrapper is added, a local build requires Gradle 8.13 installed and on PATH. Do not silently substitute a different Gradle/Kotlin/AGP version.

Run:

```bash
gradle --no-daemon :core:test
gradle --no-daemon :app:assembleDebug
```

The Android CI workflow runs these tasks. A passing core task does not prove Android compilation; a passing APK build does not prove physical-device inference or performance. Keep those verification levels separate.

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
