# JARVIS — Local-first Personal AI

JARVIS is an open-source, local-first personal AI operating system. The initial target is Android, with a platform-independent cognitive core and permissioned device capabilities.

> **Project status:** cognitive orchestration and local document-ingestion foundations are implemented. The Android app now uses the Storage Access Framework to accept an explicitly selected file. PDF, TXT and Markdown text is extracted, deterministically chunked and stored locally in Room. PDF extraction preserves one-based page provenance; scanned/image-only PDFs are detected as having no selectable text and OCR remains disabled. Retrieval, evidence-backed answers and optional online research remain the next milestones. OCR for scanned PDFs, voice, autonomous phone control, laptop agents and cloud orchestration remain deferred.

## Principles

- One authoritative orchestrator owns each task.
- Models propose structured plans; deterministic code validates state, capabilities and evidence.
- No task is reported successful without verification evidence.
- Read only user-selected documents; never scan device storage broadly.
- Online research is opt-in per task.
- Keep task state local and durable; never persist OTPs, credentials or secrets.
- No unrestricted accessibility automation or unbounded agent swarms.

## Repository layout

- `app/` — Android application shell and platform adapters.
- `core/` — platform-independent domain contracts, task orchestrator, action execution pipeline, document extraction/chunking/ingestion, state machine, plan validation and repository ports.
- `app/.../data/` — Room entities, DAO, database migrations, task/plan repository, execution journal, SAF reader and document import use case.
- `docs/` — architecture and implementation notes.

## Current core implementation

The cognitive core now includes a task orchestrator that resumes persisted lifecycle states, dependency-aware step scheduling, a typed capability/action contract, exact-action authorization and approval checks, a durable execution-journal boundary, and postcondition verification. The Android module includes a Room database/repository for tasks, versioned plans, steps, dependencies, lifecycle events and redacted execution metadata. Raw action arguments and tool output are not written to the execution journal.

The execution pipeline refuses unregistered or stale capabilities, undeclared/missing arguments, expired or mismatched policy decisions, and unapproved external/high-impact actions. It persists the RUNNING state before dispatch and requires verification before a step becomes VERIFIED. Interrupted RUNNING or OUTCOME_UNKNOWN steps are routed to an explicit reconciliation interface rather than blindly replayed.

Thirty-four core test methods cover lifecycle transitions, plan graph validation, action authorization, execution journaling, task orchestration, approval pause/resume, process-death recovery, false-success prevention, document chunking, UTF-8 text/Markdown extraction, source provenance and idempotent ingestion. All 34 methods were compiled and executed with a local Kotlin test harness; this is not a Gradle/JUnit test run. The pure Kotlin production core compiles with `kotlinc`. Room persistence and the Android document data layer pass Kotlin syntax/type checks against local API stubs, but this does not validate real Android APIs, Room annotation processing or generated code. The Android/Room Gradle build remains unverified because Gradle and the Android SDK are unavailable in the current environment.

## Build status

This initial scaffold intentionally avoids selecting a production model or online research vendor. Android SDK/Gradle build verification must be run in an Android development environment with the required SDK installed. See `docs/IMPLEMENTATION_PLAN.md`.

## First milestone

1. Cognitive core, state machine, action pipeline and Room-backed task/plan persistence.
2. Android Storage Access Framework integration for user-selected documents (implemented for single-file selection with persisted read permission and a 25 MiB import limit).
3. TXT/Markdown extraction, source-preserving passage chunking and transactional Room persistence (implemented).
4. PDF text extraction with page-level provenance (implemented with PDFBox-Android; scanned-PDF OCR remains deferred).
5. Local full-text retrieval and evidence lookup.
6. Structured model gateway with evidence IDs.
7. Citation verification and answer presentation.
8. Optional research adapter, enabled explicitly by the user.

## License

License selection is intentionally pending maintainer confirmation.
