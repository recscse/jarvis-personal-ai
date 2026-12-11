# Implementation plan — milestone 1

> **Current handoff:** For a fresh coding session, read [`AGENTS.md`](../AGENTS.md) and [`AI_AGENT_START_HERE.md`](AI_AGENT_START_HERE.md) first. The current delivery roadmap below supersedes historical sequencing notes; dated progress sections remain as implementation history. Android CI passed on merged main (run 48513517294). The active feature branch `feat/central-intelligence-task-entry` wires text and push-to-talk turns through durable task orchestration and the existing action pipeline. Device runtime, Room migration and phone-action capabilities remain separately unverified/not yet implemented.


## Current product direction and delivery roadmap

JARVIS is an Android-first, local-first personal AI operating system. One central intelligence owns each user task and coordinates conversation, personal knowledge, research, registered capabilities and bounded specialists. The model proposes structured intent/plans/actions; trusted deterministic components enforce capability allowlists, permissions, approvals, execution journaling, recovery and independent postcondition verification.

The initial Android voice interface is explicit push-to-talk. Text and voice must enter the same central task-entry path. The model currently has no general tool access and must not be allowed to invoke arbitrary Android APIs or side effects.

### Delivery milestones

1. **M0 — Build foundation:** Android CI using JDK 21, Gradle wrapper 8.14.3 and SDK 35, including Room migration tests on an emulator. <b>Passed</b> on main (run 48543810897). First target-phone install done 2026-12-10; on-device model/voice validation in progress.
2. **M1 — Central task entry:** one entry point for text and voice; persist each turn as a task; reuse the existing TaskOrchestrator, PipelineStepRunner, ActionExecutionPipeline, RoomTaskRepository and RoomExecutionJournal; return only after response-generation postconditions pass. <b>Active PR:</b> [#4](https://github.com/recscse/jarvis-personal-ai/pull/4), branch `feat/central-intelligence-task-entry`. Hosted run [48517613908](https://github.com/recscse/jarvis-personal-ai/actions/runs/48517613908) passed all 87 core tests and `:app:assembleDebug`. This verifies generation completion, not factual accuracy; Vivo T3 5G validation remains open.
3. **M2 — Structured intent and planning** (tools, routing and phone micro-models specified in `docs/SPECIALIST_MODELS_SPEC.md`, phases P1–P8; P1 tool contract implemented 2026-12-11 on `feat/tool-contract-p1`; P2 phone-info tools + rule router on `feat/phone-info-tools-p2`; P3 phone-control tools on `feat/phone-control-tools-p3`; P4 micro-model runtime on `feat/micro-runtime-p4`; P5 training pipeline on `feat/training-pipeline-p5`; P6 adoption gate + micro-model routing on `feat/specialist-adoption-p6`; P7 constrained decoding on `feat/constrained-decoding-p7`; owner training/held-out sets and device verification pending): model-backed schema-validated intent understanding; distinguish conversation, knowledge/research and actionable goals; build bounded plans with dependencies, expected outcomes, budgets and stop conditions; ask clarifying questions when needed.
4. **M3 — First real capability:** register one useful, low-risk local capability and execute it end-to-end through the existing policy, approval, journal, reconciliation and verification pipeline. Start with an already-supported local operation such as selected-document search/inspection. Do not expose arbitrary model tool calling.
5. **M4 — Complete foreground voice loop:** shared voice/text task lifecycle, transcript and progress UI, clarification, cancellation/interruption, spoken verified outcomes and human-reviewed English/Hindi/Hinglish evaluation. Keep wake-word/background listening deferred.
6. **M5 — Android reliability:** install and test on Vivo T3 5G; validate model import/inference, ASR/TTS, permissions, lifecycle, process-death recovery, database schemas/migrations, latency, memory, battery and thermal behaviour.
7. **M6 — Knowledge and research:** integrate selected-document retrieval, evidence-grounded synthesis and explicitly requested online research through the same task model.
8. **M7 — Memory and continuation:** scoped working, episodic, semantic and procedural memory with user control, inspection, retention and secret exclusion.
9. **M8 — Bounded specialists:** add research, document, planning/productivity and software-engineering workers only where delegation improves a real workflow. One central orchestrator owns the task.
10. **M9 — Laptop agent:** secure pairing, identity, revocation and versioned capability protocol; begin with approved read-only workspaces.
11. **M10 — Model evaluation/specialization:** compare local models on held-out JARVIS tasks; fine-tune only after human-reviewed, privacy-filtered evaluation data and measured baselines exist.
12. **M11 — Advanced operation:** wake-word/background audio and optional home-server/hosted deployment after foreground reliability, battery/privacy behaviour and portable contracts are established.

### Definition of done for every feature

- Inspect and reuse existing implementation before adding abstractions.
- Define observable acceptance criteria and tests before implementation.
- Deliver a complete vertical slice, not a placeholder screen or model demo.
- Cover permission denial, cancellation, errors, process death and safe recovery where applicable.
- Persist task state before side effects; never replay an unknown outcome blindly.
- Verify the actual postcondition independently. A generated answer is not proof that its claims are true.
- Run core tests and the real Android CI build; use physical-device tests for hardware/lifecycle behaviour.
- Update this plan, the dated engineering log and the private Notion JARVIS project summary.
- Commit on a focused branch and open a PR. The owner reviews and merges.

### Current implementation boundary

The active central-task-entry slice treats a local conversational turn as a durable one-step task and invokes only the trusted local conversation capability. The local model still has no registered general-purpose tools and cannot perform phone actions. The next capability milestone must add one concrete operation through the same deterministic execution boundary before any wider agent/tool surface is enabled.

---

## Historical initial milestone boundary (superseded by the current roadmap above)

Read-only question answering over user-selected PDF, TXT and Markdown files. Online research is optional and task-scoped. Scanned PDF OCR is deferred. No broad storage scan, messaging/OTP access, phone automation, write actions, voice, laptop agent or cloud orchestration in this milestone.

## Architecture sequence

1. Freeze domain contracts and task lifecycle in `core`.
2. Add repository interfaces and Room-backed task/source/evidence persistence.
3. Add SAF document selection, read-only URI access, persisted read grants and import size limits in `app`.
4. Add strict UTF-8 TXT/Markdown extraction with heading and paragraph provenance.
5. Add deterministic passage chunking and transactional Room source/passage persistence with duplicate-content protection.
6. Add PDF text extraction with page-level provenance; never treat PDF bytes as text. (Implemented using PDFBox-Android; OCR remains deferred.)
7. Add SQLite FTS retrieval and source inspection. (FTS4 indexing, transactional ingestion, lexical ranking, source-located results and passage-hash-verified evidence lookup/source inspection are implemented.)
8. Add model gateway interface and deterministic fake implementation. (Provider-independent contract and deterministic extractive test adapter are implemented; no production provider is selected.)
9. Add structured answer claims, evidence references and citation verification. (Bounded claim contract, persisted evidence resolution, structural citation checks, per-passage lexical support and deterministic English-first four-way evidence evaluation are implemented; semantic entailment and broad paraphrase understanding remain.)
10. Add optional research adapter after provider privacy, cost and terms review; test process-death recovery and benchmark on the Vivo T3 5G (8 GB RAM, 256 GB storage).

## Non-negotiable invariants

- Only selected URIs may be read.
- No document bytes are modified.
- Research adapter is never called when disabled.
- Model output cannot change permissions or task scope.
- Unknown evidence IDs and claims without evidence are rejected or visibly marked.
- A citation's structural validity is not proof of semantic entailment. The core now runs a deterministic English-first four-way evidence evaluator (SUPPORTED / CONTRADICTED / INSUFFICIENT / AMBIGUOUS), in addition to per-passage lexical support. It detects explicit negation, selected opposite predicates, numeric conflicts, certainty inflation, explicit historical/current mismatch and contradictions in retrieved passages omitted from the model citations. This is a conservative guardrail, not general semantic entailment.
- Task state is durable before introducing long-running/background work.
- Secrets and unrelated private data are never persisted or logged.

## Immediate engineering work remaining

- Implemented the platform-independent document ingestion port and idempotent ingestion service. Duplicate content is not re-indexed; changed content at an existing source identity is reported rather than silently overwritten.
- Implemented strict UTF-8 TXT/Markdown extraction with Markdown heading paths and source-block offsets.
- Implemented Android SAF selection, read-only access, persisted URI read permission and a 25 MiB streaming read limit.
- Implemented Room source/passage entities, atomic source-plus-passage insertion, content-hash uniqueness and a 1-to-2 migration.
- PDF text extraction is implemented with PDFBox-Android 2.0.27.0. Text is extracted page-by-page, bounded to 2,000 pages and 10 million extracted characters, and each passage retains its one-based page locator. Image-only/scanned PDFs fail clearly; OCR remains deferred.
- SQLite FTS4 index, bounded candidate retrieval, deterministic lexical ranking and Android search UI are implemented. Results retain source name, page/heading/block location and matched terms. The Room 2-to-3 migration backfills the index.
- Search results can be opened in a source-inspection panel. Evidence IDs resolve only to persisted passages; passage text SHA-256 and source fingerprint format are validated before evidence is returned. Original file bytes are intentionally not retained, so the import-time source fingerprint cannot be re-hashed later.
- The provider-independent `ModelGateway`, deterministic extractive test adapter and bounded structured claim output are implemented. `AnswerGenerationService` refuses to call a model when evidence IDs are missing or invalid, validates output shape and verifies that each claim cites known persisted evidence.
- Structural citation validity and lexical overlap are not semantic entailment. Evidence Intelligence 2.0 adds a bounded English/Hindi/Hinglish lexical normalizer, conservative entity mismatch and selected comparison checks, plus a 31-case curated challenge corpus. These fixtures are engineer-authored regression examples, not human-reviewed held-out data and not an accuracy benchmark. A pluggable `SemanticEvidenceJudge` and `HybridClaimEvidenceEvaluator` can combine a future local semantic model with deterministic checks; deterministic contradictions cannot be overridden, semantic support must be cited and above an explicitly configured score threshold, and mixed evidence remains ambiguous. The score is not a calibrated probability. No production semantic model is configured.
- Android now exposes an explicitly labelled extractive evidence review from retrieved local passages. It uses `DeterministicExtractiveModelGateway`, so it is a source-review workflow, not natural-language answer generation. The Android app/Room Gradle build, KSP, migration and target-device UI remain unverified.
- Actual Room migration tests and Android Gradle/KSP build remain unverified until a real Android toolchain is available. Direct SQLite FTS4 SQL and a pure Kotlin retrieval smoke test pass, but they do not substitute for Room/Android integration tests.

## Evidence Intelligence 2.0 — implementation status

Implemented locally:
- Shared bounded token normalization for common English paraphrases and a small Hindi/Hinglish vocabulary, used by both lexical claim support and evidence evaluation.
- Explicit negation detection in English, Hindi and Hinglish; simple named-entity mismatch filtering; selected comparison reversal checks; Hindi danda sentence splitting; stricter 0.70 support coverage and a lower conflict-only overlap floor so opposite predicates/numbers are not missed merely because the conflicting word differs.
- 31 curated regression fixtures spanning paraphrases, Hindi/Hinglish, negation, temporal scope, named entities, comparisons, numeric conflicts, certainty, mixed sources and unrelated evidence.
- `SemanticEvidenceJudge` and `HybridClaimEvidenceEvaluator` contracts with a configurable score threshold, cited-support requirement and deterministic contradiction floor. This is an integration seam only; no model runtime is present and the score threshold has not been calibrated.
- Android “Review retrieved evidence” flow that verifies stored passage hashes and displays extractive excerpts, verdicts, reasons and source locations. It explicitly states that excerpts are not an AI-generated answer.

Verification:
- Pure Kotlin core compilation passed.
- All 70 core test methods passed using a local Kotlin reflection runner and Kotlin test assertions; this is not Gradle/JUnit.
- All 31 curated challenge fixtures matched their authored expected verdicts. This is regression conformance only, not independent accuracy evidence.
- `git diff --check` passed after final review.
- NOT VERIFIED: Android Gradle build, Room KSP/schema generation, actual Room migration, emulator/device UI test, semantic model integration, semantic threshold calibration and Vivo T3 5G performance/thermal/battery measurements. The current environment has no Gradle executable, Android SDK or attached target device. No model download, paid API or cloud service was added.

## Android build and device verification gate

- [x] Add GitHub Actions CI for the actual Gradle core/JUnit tests and Android debug APK compilation using JDK 17, Gradle 8.13 and Android SDK 35.
- [x] Obtain a passing hosted CI run for the merged main commit: run 48513517294 completed successfully with :core:test and :app:assembleDebug.
- [ ] Add/execute Room schema and migration tests using the Android/Room runtime.
- [ ] Install and exercise the APK on the Vivo T3 5G; record model import, streaming, interruption, context compaction, ASR/TTS, memory, latency, battery and thermal results.
- [ ] Benchmark at least two compatible model/runtime configurations before selecting a default.

The hosted CI run verifies the Gradle/JUnit core tests and Android debug APK compilation for the tested commit. It does not verify Room migration behaviour, model inference, ASR/TTS runtime or physical-device performance. See `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`.

## Build verification

- Hosted Android CI passed on merged main commit `cef92d85933873f0e21cade5648eeb825c5667ab`, run [48513517294](https://github.com/recscse/jarvis-personal-ai/actions/runs/48513517294).
- The workflow ran `:core:test` and `:app:assembleDebug` with JDK 17, Gradle 8.13 and Android SDK 35.
- This does not establish physical-device behaviour, Room migration correctness, successful model inference, offline speech availability or Vivo T3 5G performance.
- Re-run the same CI gate for every feature branch and test hardware-dependent behaviour on the actual device.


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


## Progress update — deterministic Evidence Intelligence baseline

Implemented in the platform-independent Kotlin core:
- Added a pluggable `ClaimEvidenceEvaluator` interface and deterministic `RuleBasedClaimEvidenceEvaluator`.
- Every claim receives one verdict: `SUPPORTED`, `CONTRADICTED`, `INSUFFICIENT` or `AMBIGUOUS`.
- Evaluates all retrieved passages, requires supporting evidence to be cited, and detects relevant contradictions even if the model omits those passages from its citations.
- Checks sentence-level explicit negation, a bounded set of opposite predicates, conflicting numeric values, certainty inflation and explicit past/current scope mismatch. Mixed support and contradiction is `AMBIGUOUS`.
- Tightened lexical support so one individual cited passage must carry sufficient claim-term coverage; unrelated passages cannot combine partial word overlap into apparent support.
- Integrated evidence verdicts into `AnswerGenerationService`; the result distinguishes structural citation validity, lexical support and evidence-verdict validation.
- Added a versioned, handcrafted English regression fixture corpus and tests for all four verdicts, mixed/omitted contradictions, uncited-only support, unknown evidence and answer-service rejection.

Verification:
- `kotlinc core/src/main/kotlin -cp .../kotlinx-coroutines-core-jvm.jar` passed.
- All 64 core test methods passed in a local reflection harness using Kotlin test assertions; this is not Gradle/JUnit.
- `git diff --check` passed.
- NOT VERIFIED: Android Gradle build, Room KSP/schema generation, actual Room migration, UI integration or target-device tests.

Limitations: this is a deterministic English-first guardrail baseline, not a semantic entailment/NLI model. It does not reliably solve paraphrases/synonyms, entity attribution, coreference, nuanced comparisons, cross-sentence reasoning or Hindi/Hinglish. The fixture corpus is small and handcrafted, not a representative accuracy benchmark. No production model provider, paid API, cloud service or model download was added.

Next: expand a held-out, human-reviewed evaluation corpus; add entity/temporal/paraphrase challenge cases; benchmark local semantic verification on the Vivo T3 5G; then connect verdicts to Android UI and complete Android build/device verification.


# Voice milestone 1 — on-device push-to-talk

## Delivered in source

- [x] Explicit push-to-talk control and runtime microphone permission.
- [x] On-device Android SpeechRecognizer path on API 31+; no network recognizer fallback.
- [x] Device-locale recognition request with offline preference.
- [x] Recognized text routes into the existing local document retrieval service.
- [x] Spoken response is generated only from the highest-ranked retrieved passage and includes its source and page/heading location.
- [x] Offline TTS voice selection filters out network-required voices and requires a matching device language.
- [x] Stop-speaking control and interruption by starting a new voice capture.
- [x] Recognition is cancelled and TTS stopped when the Activity leaves the foreground.
- [x] Missing offline recognizer/voice is reported; no silent cloud fallback.

## Not yet delivered

- [ ] Android Gradle build, permission flow, recognizer and TTS verification on the Vivo T3 5G.
- [ ] Hindi, English and Hinglish speech evaluation across noise conditions; current request uses the device locale and does not guarantee code-switching quality.
- [ ] Streaming partial transcripts and natural end-of-turn detection.
- [ ] Production conversational model connected to the central task orchestrator.
- [ ] Multi-turn contextual dialogue, clarification and task continuation.
- [x] Wake-word activation in a visible microphone foreground service (source-implemented 2026-12-11; opt-in; on-device speech-recogniser loop; see D-008, pending D-009).
- [ ] Wake-word device verification and battery measurement on the target phone (checklist in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`).

## Acceptance boundary

Milestone 1 is source-implemented but not device-verified. It supports a single explicit voice query against already imported documents and reads back a source-grounded excerpt. It must not be described as general voice conversation or autonomous voice-controlled phone operation. No paid service, cloud endpoint or model download was introduced.


# Local conversational model — milestone 2

## Delivered in source

- [x] Added a platform-independent `ConversationalModelGateway` and `ConversationOrchestrator` as the single entry point for typed and spoken user turns.
- [x] Each turn retrieves up to four passages from explicitly imported documents and resolves them through `PassageEvidenceLookupService`; only hash-verified stored passages are passed to the model.
- [x] Added bounded prompt construction with source provenance and explicit untrusted-document boundaries.
- [x] Added LiteRT-LM Android integration using a user-selected `.litertlm` file; model weights are copied into app-private storage, fingerprinted and remembered locally. No model download, cloud inference, API key or INTERNET permission is added.
- [x] Engine initialization, conversation creation, streaming, cancellation and closure are serialized on one dedicated single-thread executor. Engine and conversation resources are closed in the required order.
- [x] Added streamed response updates, multi-turn session context, explicit conversation reset and spoken response playback for voice-originated turns.
- [x] Model has no registered tools and is explicitly instructed not to claim actions or treat document text as instructions. The existing deterministic task/action authorization pipeline remains separate.
- [x] Upgraded build plugins to AGP 8.13.0, Kotlin 2.3.0 and KSP 2.3.4; added LiteRT-LM Android 0.18.0.

## Runtime and model boundary

- CPU backend is the initial compatibility baseline. GPU/NPU selection is deferred until target-device runtime support and performance are measured.
- JARVIS does not bundle or download model weights. The user imports a compatible `.litertlm` file through the system document picker. Model import is capped at 3 GiB and stored under app-private files.
- The Google LiteRT-LM API supports streamed multi-turn conversations; model selection and performance remain hardware-dependent. The initial target remains Vivo T3 5G (8 GB RAM / 256 GB storage).
- The model's natural-language output is not independently sentence-verified by the existing claim/evidence evaluator. The UI labels it as model output and separately shows the local document context used.
- No tool calling is enabled. Phone actions, messaging, calendar changes, external communication and other side effects remain unavailable to the model until explicit typed capability adapters and authorization/verification wiring are implemented.

## Verification

- Pure Kotlin production core compiled with the available `kotlinc`.
- All 78 core test methods passed in a local reflection harness using Kotlin test assertions (not Gradle/JUnit).
- Four standalone conversation smoke checks passed: prompt provenance/injection boundary, context size/count limits, retrieval-to-model orchestration and streamed partial response forwarding.
- LiteRT-LM Android adapter compiled against temporary API stubs matching the documented API signatures; this is a syntax/type smoke check only, not compilation against the actual AAR.
- `git diff --check` passed.
- NOT VERIFIED: Gradle/AGP/KSP dependency resolution, actual LiteRT-LM AAR compilation, Android APK build, Room schema generation/migrations, physical model import, model initialization, streamed inference, ASR/TTS integration, and Vivo T3 5G latency/memory/thermal/battery measurements. This environment has no Gradle executable, Android SDK or attached device.

## User setup required after the source is built

1. Obtain a compatible `.litertlm` model from the LiteRT Community model collection and check its model card/license. A small Qwen3-0.6B model is the first benchmark candidate, not a final model selection.
2. Install the JARVIS debug build on the Vivo T3 5G.
3. In JARVIS, select the `.litertlm` file from the device's file picker and wait for local initialization.
4. Test text conversation, follow-up context, clear-conversation, push-to-talk and offline TTS.
5. Record first-load time, time-to-first-token, tokens/second, peak memory, battery and thermal behaviour before considering GPU or a larger model.

## Still pending

- [ ] Build and run on a real Android SDK/device; fix any actual LiteRT-LM API, native runtime or Room KSP integration issues found.
- [ ] Benchmark at least two candidate models/backends on the Vivo T3 5G and select a default based on measured quality, latency, RAM and battery.
- [x] Add conversation context compaction/token budgeting with a configurable fallback estimator; replace the heuristic with a model-specific tokenizer/context limit when supported and validate on-device.
- [ ] Add human-reviewed held-out evaluations for English, Hindi and Hinglish, including speech recognition and answer quality.
- [ ] Connect bounded specialist workers and typed capability proposals through the existing task orchestrator; keep all side effects behind deterministic policy, approvals and independent verification.
- [ ] Add wake-word/background audio only after foreground voice, interruption and battery behaviour are stable.
