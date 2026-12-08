# Implementation plan — milestone 1

## Approved product boundary

Read-only question answering over user-selected PDF, TXT and Markdown files. Online research is optional and task-scoped. Scanned PDF OCR is deferred. No broad storage scan, messaging/OTP access, phone automation, write actions, voice, laptop agent or cloud orchestration in this milestone.

## Architecture sequence

1. Freeze domain contracts and task lifecycle in `core`.
2. Add repository interfaces and Room-backed task/source/evidence persistence.
3. Add SAF document selection, read-only URI access, persisted read grants and import size limits in `app`.
4. Add strict UTF-8 TXT/Markdown extraction with heading and paragraph provenance.
5. Add deterministic passage chunking and transactional Room source/passage persistence with duplicate-content protection.
6. Add PDF text extraction with page-level provenance; never treat PDF bytes as text. (Implemented using PDFBox-Android; OCR remains deferred.)
7. Add SQLite FTS retrieval and source inspection.
8. Add model gateway interface and deterministic fake implementation.
9. Add structured answer claims, evidence references and citation verification.
10. Add optional research adapter after provider privacy, cost and terms review; test process-death recovery and benchmark on the Vivo T3 5G (8 GB RAM, 256 GB storage).

## Non-negotiable invariants

- Only selected URIs may be read.
- No document bytes are modified.
- Research adapter is never called when disabled.
- Model output cannot change permissions or task scope.
- Unknown evidence IDs and claims without evidence are rejected or visibly marked.
- A citation's structural validity is not proof of semantic entailment; semantic claim-support evaluation remains a required test layer.
- Task state is durable before introducing long-running/background work.
- Secrets and unrelated private data are never persisted or logged.

## Immediate engineering work remaining

- Implemented the platform-independent document ingestion port and idempotent ingestion service. Duplicate content is not re-indexed; changed content at an existing source identity is reported rather than silently overwritten.
- Implemented strict UTF-8 TXT/Markdown extraction with Markdown heading paths and source-block offsets.
- Implemented Android SAF selection, read-only access, persisted URI read permission and a 25 MiB streaming read limit.
- Implemented Room source/passage entities, atomic source-plus-passage insertion, content-hash uniqueness and a 1-to-2 migration.
- PDF text extraction is implemented with PDFBox-Android 2.0.27.0. Text is extracted page-by-page, bounded to 2,000 pages and 10 million extracted characters, and each passage retains its one-based page locator. Image-only/scanned PDFs fail clearly; OCR remains deferred.
- SQLite FTS index, retrieval, fake model/research adapters and end-to-end answer tests remain to be implemented.
- Actual Room migration tests and Android Gradle/KSP build remain unverified until a real Android toolchain is available.

## Build verification

Run with Android Studio or a machine with JDK 17, Android SDK platform 35 and Gradle 8.11+ available. The initial environment used to create this scaffold did not include the Android SDK/Gradle toolchain, so no build result is claimed.


## Progress update — cognitive-core foundations

Implemented in the local repository:
- Typed plan model with version, objective, dependencies and expected final outcome.
- Deterministic task and step transition policy, including terminal-state protection and explicit handling of unknown execution outcomes.
- Structural plan validator for blank fields, duplicate IDs, missing dependencies and dependency cycles.
- Platform-independent `TaskRepository` port; implementations must persist transitions and lifecycle events atomically.
- Unit tests for normal lifecycle, terminal states, approval resume, unknown outcomes and plan graph validation.

Still not implemented:
- Durable Room adapter and transaction/event implementation.
- Full orchestrator/use-case runtime.
- Document access, parsing, indexing, model gateway and UI integration.

The transition policy is a core primitive, not yet a complete runtime. `OUTCOME_UNKNOWN` is not directly retryable: the caller must first reconcile the actual side-effect state.


## Progress update — orchestration and durable execution foundations

Implemented in the local repository:
- Typed capability manifests, action proposals, authorization decisions, execution results and verification results.
- Deterministic action pipeline that validates capability registration/version, declared and required arguments, exact-action policy digest, policy expiry and approval requirements.
- Mandatory approval floor for external and high-impact capabilities, even if a manifest is misconfigured without an approval flag.
- Execution journal contract that persists RUNNING before capability dispatch and records the executor outcome before verification.
- Stable SHA-256 action digest over task/plan/step, capability version, target, sorted arguments, expected postcondition and trusted capability risk/side-effect declarations.
- Task orchestrator with durable lifecycle transitions, plan validation, dependency-aware step scheduling, approval pause/resume, and final postcondition verification.
- Pipeline step runner that refuses to mark a step VERIFIED unless the execution journal has durably recorded SUCCEEDED_UNVERIFIED and independent verification passes.
- Room database/repository for tasks, versioned plans, plan steps, dependencies, stop conditions, task/step lifecycle events and execution metadata. State changes and their corresponding events are performed transactionally using compare-and-set status updates.
- Execution metadata intentionally excludes raw arguments and tool output content. It records action digest, capability identity, status, side-effect state and error category.
- Twenty-two core test methods compiled and executed with a local Kotlin test harness, covering the action pipeline, task orchestration, approval pause/resume, process-death recovery, journal ordering and false-success prevention. This is not a Gradle/JUnit test run.

Important implementation boundary:
- `StepReconciler` remains an explicit required adapter for interrupted RUNNING, OUTCOME_UNKNOWN or SUCCEEDED_UNVERIFIED steps. A provider-specific read-after-write check must establish the actual state before retry or completion.
- Pure Kotlin production core compilation passes with `kotlinc`. Room adapter Kotlin source also passes a syntax/type check against local API stubs, but this does not validate real Room annotations or generated code.
- Room annotation processing, Android compilation, database migration tests and the full Gradle/JUnit suite have not been verified in this environment because Gradle and the Android SDK are unavailable.
- Historical note: at the time of the cognitive-core milestone, Android UI and document parsing were not wired yet. The later selected-document and PDF progress entries below supersede this snapshot; local retrieval, model gateway and answer presentation remain outstanding.

The next vertical slice is to implement the selected-document capability and `StepReconciler`, then connect SAF, parsers and retrieval to the same orchestration path.

## Autonomous execution policy

The repository-level working contract is in `AGENTS.md`; durable session-by-session evidence is recorded in `docs/ENGINEERING_LOG.md`. Engineering sessions should automatically choose the highest-priority unblocked implementation task, implement and test it, update progress, commit locally, and continue while execution capacity remains. Routine "next" prompts are not required. This policy does not imply a persistent background process; unattended execution requires a separately configured runner with repository access.

## Progress update — document-domain and chunking foundation

Implemented in `core/documents`:
- Platform-independent document metadata and supported-type classification for PDF, plain text and Markdown.
- Source locators that preserve one-based PDF page numbers, heading paths and stable block indexes.
- Extracted-document invariants and passage chunk contracts with stable source IDs, original-block UTF-16 offsets and SHA-256 passage hashes.
- Deterministic chunking with bounded overlap and preference for paragraph, sentence and word boundaries.

Verification: all production Kotlin core sources compile with the installed `kotlinc`; a standalone smoke test confirmed short-document handling, multi-chunk limits, original-text offset fidelity and adjacent-chunk overlap. This is not a Gradle/JUnit run. Android SAF, actual PDF parsing, Room persistence for sources/chunks, FTS indexing and UI remain unimplemented.
