# JARVIS — Local-first Personal AI

> **AI coding assistant entry point:** Start with [`AGENTS.md`](AGENTS.md) and [`docs/AI_AGENT_START_HERE.md`](docs/AI_AGENT_START_HERE.md). They explain how to recover project context from a fresh clone, sync GitHub with the private Notion project page, check the current milestone and continue without relying on chat history. Tool-specific entry points are provided for Claude Code, Gemini, Cursor, Cline and GitHub Copilot.


JARVIS is an open-source, local-first personal AI operating system. The initial target is Android, with a platform-independent cognitive core and permissioned device capabilities.

> **Project status:** the Android-first cognitive core, selected-document ingestion, local FTS retrieval, passage integrity checks and deterministic evidence review are implemented in source. The app now has an explicit on-device push-to-talk path and a LiteRT-LM conversational runtime: the user imports a local `.litertlm` model, then text and voice share one multi-turn conversation coordinator. Each turn retrieves up to four relevant passages from user-imported documents and verifies their stored passage hashes before adding them as bounded, untrusted context. A configurable estimated context budget compacts long conversations by replaying the newest complete turns after a model reset; replayed history is explicitly untrusted and fresh document evidence is retrieved for every turn. Inference uses the LiteRT-LM CPU backend as a conservative baseline; GPU selection and Vivo T3 5G performance benchmarking remain pending. No model weights, paid API or cloud inference endpoint are bundled. Hosted Android CI now passes the real Gradle core tests and Android debug APK compilation (run 48513517294). Room migration behaviour, physical-device inference, ASR/TTS runtime and Vivo T3 5G performance still require device/integration validation. The existing extractive evidence-review panel remains separate from generated conversation and does not independently verify every model-generated sentence. Autonomous phone actions, background wake word, laptop agents and cloud orchestration remain deferred.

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
- `core/` — platform-independent domain contracts, task orchestrator, action execution pipeline, document extraction/chunking/ingestion, FTS retrieval, evidence lookup, provider-independent model gateway and answer and lexical-support validation, state machine, plan validation and repository ports.
- `app/.../data/` — Room entities, DAO, database migrations, task/plan repository, execution journal, SAF reader and document import use case.
- `docs/` — architecture and implementation notes.

## Current core implementation

The cognitive core now includes a task orchestrator that resumes persisted lifecycle states, dependency-aware step scheduling, a typed capability/action contract, exact-action authorization and approval checks, a durable execution-journal boundary, and postcondition verification. The Android module includes a Room database/repository for tasks, versioned plans, steps, dependencies, lifecycle events and redacted execution metadata. Raw action arguments and tool output are not written to the execution journal.

The execution pipeline refuses unregistered or stale capabilities, undeclared/missing arguments, expired or mismatched policy decisions, and unapproved external/high-impact actions. It persists the RUNNING state before dispatch and requires verification before a step becomes VERIFIED. Interrupted RUNNING or OUTCOME_UNKNOWN steps are routed to an explicit reconciliation interface rather than blindly replayed.

The core test source set covers lifecycle, authorization, ingestion, retrieval, evidence, conversation orchestration and central task entry. The merged main commit passed the hosted Gradle/JUnit `:core:test` task and Android `:app:assembleDebug` build in CI run 48513517294. PR #4 adds the central task-entry integration and its tests; its own CI must pass before those changes are considered verified. Room migration execution, LiteRT-LM inference on-device, recognizer/TTS runtime and Vivo T3 5G UI/performance remain unverified until device/integration tests are completed.

## Central task entry — active feature branch

The `feat/central-intelligence-task-entry` branch routes both typed and push-to-talk turns through `CentralTaskEntry`. Each turn is persisted as a task and executed through the existing `TaskOrchestrator`, `PipelineStepRunner` and `ActionExecutionPipeline`, using the Room task repository and execution journal. The registered capability in this slice is deliberately limited to local conversational response generation. The model still has no general-purpose tools and cannot perform phone actions.

The step's postcondition verifies that a non-empty response was generated and durably recorded as verified. This is execution verification only; it does not establish that model-generated claims are factually correct. Interrupted execution is not automatically replayed. A later milestone will add structured intent/planning and the first concrete local capability through the same authorization and verification boundary.

## Automated Android build gate

GitHub Actions now runs the real Gradle core test task and Android debug APK build for pull requests to `main` and pushes to `main`. The workflow uses JDK 21, the repository Gradle wrapper (8.14.3) and Android SDK 35, and runs Room migration tests on an emulator; the build compiles the declared LiteRT-LM dependency and Room/KSP integration. A successful run publishes the debug APK as a workflow artifact. The gate passed on merged main in run 48513517294; every feature branch must pass its own current-head run before merge. CI does not replace Room migration or physical-device acceptance. See `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` for the acceptance checklist and Vivo T3 5G test protocol.

## Build status

The app uses the provider-independent model boundary with LiteRT-LM as its first local Android runtime. Model weights are user-selected and stored in app-private storage; no automatic download or cloud provider is configured. Android SDK/Gradle build verification must be run in an Android development environment with the required SDK installed. See `docs/LOCAL_MODEL_RUNTIME.md` and `docs/IMPLEMENTATION_PLAN.md`.

Requires JDK 21 and Android SDK 35. Build and test with `./gradlew :core:test :app:assembleDebug`.

## First milestone

1. Cognitive core, state machine, action pipeline and Room-backed task/plan persistence.
2. Android Storage Access Framework integration for user-selected documents (implemented for single-file selection with persisted read permission and a 25 MiB import limit).
3. TXT/Markdown extraction, source-preserving passage chunking and transactional Room persistence (implemented).
4. PDF text extraction with page-level provenance (implemented with PDFBox-Android; scanned-PDF OCR remains deferred).
5. Local full-text retrieval, ranked source-located passages and integrity-checked evidence lookup (implemented with SQLite FTS4 and a local search/inspection UI).
6. Provider-independent model gateway, deterministic extractive test adapter and structured answer claims with evidence IDs (implemented).
7. Structural citation checks, per-passage lexical support, four-way deterministic evidence verdicts and a 31-case English/Hindi/Hinglish challenge corpus are implemented. A pluggable semantic-judge contract is available, but no model is configured; the challenge corpus is not human-reviewed or held-out. Android exposes an explicitly labelled extractive evidence review, not a generated answer. Real model benchmarking and production semantic evaluation remain.
8. Optional research adapter, enabled explicitly by the user.

## License

License selection is intentionally pending maintainer confirmation.


## Voice milestone 1 — on-device push-to-talk

The Android app now includes an explicit microphone action, runtime microphone permission, Android on-device speech recognition (Android 12+ with an installed on-device recognizer), and local document retrieval from the recognized query. It reads the strongest retrieved source excerpt and its document/page location through an installed offline TTS voice matching the device language. The user can stop speech or interrupt it by starting a new voice capture. There is no network speech-recognition fallback and no network TTS voice selection. If offline speech resources are unavailable, the app reports that limitation and keeps results visible.

This voice slice is now connected to the local conversational model runtime described in `docs/LOCAL_MODEL_RUNTIME.md`. Speech recognition supports push-to-talk, hands-free conversation and an opt-in "Hey JARVIS" wake word that runs the on-device recogniser in a visible microphone foreground service (no audio stored; not yet device-verified). Streamed partial ASR and natural turn detection are not implemented. Android build and physical-device testing remain required.


## Local conversational model — milestone 2

JARVIS now integrates the LiteRT-LM Android Kotlin runtime behind a local conversation gateway. Select a `.litertlm` model file through Android's document picker; JARVIS copies it to private app storage, fingerprints it and remembers the selected path. The engine initializes off the UI thread and is owned by one dedicated single-thread executor. Text and push-to-talk voice both enter `ConversationOrchestrator`, which retrieves at most four local passages, verifies each stored passage hash, bounds the excerpt size and labels document text as untrusted context. The model maintains multi-turn session context until the user clears the conversation. The model has no registered tools and cannot execute phone actions.

The current inference backend is CPU-only as a compatibility baseline. Start by testing a small `.litertlm` model such as Qwen3-0.6B from the LiteRT Community model collection; verify the model card, license, exact file format and target-device suitability before use. JARVIS does not download model weights. See `docs/LOCAL_MODEL_RUNTIME.md`. The actual model, device latency, memory, battery and thermal performance still require measurement on the Vivo T3 5G.
