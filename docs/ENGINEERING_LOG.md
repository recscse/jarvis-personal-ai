# JARVIS Engineering Log

## 2026-12-09 — Autonomous engineering workflow established

- Added the repository-level engineering contract in `AGENTS.md` so future engineering sessions can resume without asking the owner to restate routine instructions.
- Created the reusable `JARVIS Autonomous Engineering` agent skill in the connected skill library. It is enabled and discoverable.
- Re-inspected the repository. Current HEAD before this entry: `4eb3148 feat(core): add orchestrator and durable execution journal`; working tree was clean.
- Confirmed the first product vertical slice remains unimplemented: selected-document access, parsing, indexing, retrieval and answer presentation are not present in the source tree.
- No code feature is claimed complete by this workflow setup. The next implementation task is the document-source domain and ingestion boundary, followed by Android SAF integration.
- Environment limitation: a repository-level contract and reusable skill do not themselves run as a persistent background process. Continuous unattended execution requires an actual runner with repository access and configured triggers; do not represent this session as such a runner.

## 2026-12-09 — Document domain and chunking foundation

- Added `DocumentSource`, supported document media types, `SourceLocator`, `ExtractedBlock`, `ExtractedDocument` and `PassageChunk` contracts in the platform-independent core.
- Added deterministic paragraph/sentence/word-aware chunking with configurable bounded overlap, original-block UTF-16 offsets and SHA-256 passage fingerprints.
- Added unit-test cases for short documents, bounded chunk lengths, offset fidelity, overlap and invalid inputs.
- Verification: `kotlinc core/src/main/kotlin -d /tmp/jarvis-core.jar` passed. A standalone smoke test passed (`DOCUMENT_CHUNKER_SMOKE_OK`, 20 chunks for the long fixture). Gradle/JUnit was not run because Gradle is unavailable.
- Next: add a document ingestion/repository port and tests for source registration, duplicate content and re-ingestion semantics; then implement Android SAF selection and durable URI permission handling.

## 2026-12-09 — Selected TXT/Markdown document import and local persistence

- Added `DocumentRepository` and `DocumentIngestionService` contracts. Source registration and passage insertion are atomic; same-source/same-content and same-content/different-source imports are idempotent; changed content for an existing source identity is reported instead of silently overwritten. The service reconciles a concurrent unique-key race by reading the winning record.
- Added strict UTF-8 text extraction for TXT and Markdown. Markdown headings are preserved as heading paths; paragraphs and fenced code blocks retain source-block offsets. Malformed UTF-8 is rejected instead of silently replaced.
- Added Android Storage Access Framework single-document selection, explicit read-only persisted URI grants, MIME/extension validation, SHA-256 source fingerprinting and a 25 MiB streaming import limit. No broad storage permission or directory scan was added.
- Added Room document source and passage entities with a foreign key, unique content hash, stable passage identity, original block offsets and a transactional source-plus-passages insert. Added database migration 1 -> 2.
- Wired the Android selection flow to import TXT/Markdown into the local Room database. PDF selection and read permission are retained, but the app explicitly reports that PDF text extraction is not yet available; it never interprets PDF bytes as text. Question answering remains disabled until retrieval and evidence verification exist.
- Verification: all 34 core test methods passed using the local Kotlin test harness (not Gradle/JUnit); pure Kotlin production core compilation passed. Room and Android document data-layer source passed Kotlin syntax/type checks against local API stubs. `git diff --check` passed.
- Not verified: actual Android compilation, Room KSP generation, generated schema validation, real SQLite migration execution, and device testing. The environment has no Gradle executable or Android SDK.
- Next: add and test the PDF text extraction adapter with page provenance, then implement local FTS retrieval and source-inspection evidence APIs. Do not enable Ask JARVIS until retrieved passages can be independently cited and verified.


## 2026-12-09 — PDF text extraction with page provenance

- Added the PDFBox-Android adapter for explicitly selected PDF bytes. It initializes the Android resource loader, extracts text one page at a time, and enforces 2,000-page and 10-million-character extraction limits.
- Added a platform-independent PDF page-text parser that splits paragraphs, preserves one-based page numbers, orders pages deterministically and rejects empty/image-only PDFs with an explicit OCR-not-enabled error.
- Wired PDF extraction into the existing SAF -> extraction -> deterministic chunking -> Room ingestion path. PDF, TXT and Markdown now share the same idempotent ingestion contract.
- Added core tests for page provenance, page ordering, empty/scanned PDF handling, invalid source type and duplicate page numbers.
- Dependency: `com.tom-roush:pdfbox-android:2.0.27.0` (Maven Central; upstream project documents Android support and initialization requirements).
- Verification: pure Kotlin production core compilation passed; all 37 core test methods passed in the local reflection-based Kotlin harness (not Gradle/JUnit); PDF adapter and import use case passed Kotlin syntax/type checks against local Android/PDFBox/Room API stubs; `git diff --check` passed.
- Not verified: real Gradle dependency resolution, Android app compilation, PDFBox runtime extraction against real PDF fixtures, and device testing. The container has no Gradle executable or Android SDK.

## 2026-12-09 — Local full-text retrieval and source-located results

- Added a platform-independent `PassageSearchService` and repository port. Queries are Unicode-tokenized before becoming a quoted FTS expression, preventing raw user query syntax from being interpreted as SQLite FTS operators.
- Added deterministic lexical ranking over bounded FTS candidates using term coverage, term frequency normalized by passage length, and exact token-sequence phrase bonus. Results preserve passage/source IDs, display name, page/heading/block locator, ordinal and matched terms. The service does not generate answers or invent source claims.
- Added a Room FTS4 virtual table for extracted passage text. Passage IDs are explicitly `UNINDEXED`; only extracted text participates in matching. Passage rows and FTS rows are inserted in the same Room transaction. The 2 -> 3 migration backfills the index from existing passages.
- Extended `RoomDocumentRepository` with the FTS search adapter and connected the Android screen to local search results, including PDF page numbers and Markdown heading paths. Search is read-only and remains available without a model provider or network connection.
- Added core unit tests for relevance ordering, provenance retention, empty queries, query sanitization and duplicate candidate handling.
- Verification: all production Kotlin core sources compile with `kotlinc`; all 46 core test methods now pass in a local Kotlin reflection-based harness using Kotlin test assertions (not Gradle/JUnit); standalone coroutine retrieval smoke test passed (`PASSAGE_SEARCH_SMOKE_PASSED`); SQLite FTS4 virtual-table + join + MATCH and migration backfill checks passed; `git diff --check` passed.
- Not verified: Gradle/JUnit suite, Room KSP annotation processing, generated Room schema validation, actual Android build, migration execution through Room, and device testing. This environment has no Gradle executable or Android SDK. SQLite FTS SQL was exercised directly with Python's SQLite build, not through Room.
- Known retrieval boundary: the initial candidate set is capped at 500 and ranked with deterministic lexical scoring. This is not semantic/vector retrieval, stemming, multilingual relevance tuning or answer generation. Next: add evidence lookup and a source-inspection view, then a provider-independent model gateway with deterministic fake adapter and citation verification.


## 2026-12-09 — Passage evidence lookup and source inspection

- Added a platform-independent evidence repository port and lookup service. Callers can resolve only stable passage IDs already present in the local document store; unknown IDs are reported as missing rather than accepting caller/model-supplied text.
- Evidence lookup validates the requested ID matches the returned record, validates source fingerprint and passage hash formats, and recomputes SHA-256 over the stored passage text before returning it as verified evidence. Duplicate IDs are collapsed and requests are bounded to 50 IDs.
- Extended the Room adapter with a source/passage join that returns the exact indexed text, stored text hash, source display name/type, source-file fingerprint and page/heading/block provenance.
- Added an Android “Inspect source” action to search results. It reloads evidence by ID, verifies the passage hash and displays the exact indexed passage and provenance. The UI explicitly distinguishes the import-time source-file fingerprint from a fresh hash of original bytes; raw document bytes are not retained.
- Added core tests for verified provenance, missing/forged IDs, tampered passage text, malformed source hashes and duplicate IDs.
- Verification: all production Kotlin core sources compile with `kotlinc`; all 46 core test methods pass in the local reflection-based harness (not Gradle/JUnit); standalone evidence smoke test passed (`PASSAGE_EVIDENCE_SMOKE_PASSED`); Room document adapter passed Kotlin syntax/type compilation against local Room/JSON API stubs; `git diff --check` passed.
- Not verified: Gradle/JUnit suite, real Room KSP processing/schema validation, Android app build, Room migration test and device UI test. The environment has no Gradle executable or Android SDK.
- Next: implement the provider-independent model gateway and deterministic fake model, then structured answer claims tied exclusively to verified evidence IDs and citation verification.


## 2026-12-09 — Provider-independent model gateway and grounded answer contract

- Added a provider-independent `ModelGateway` interface with bounded request/evidence/claim contracts. Source passages are passed as evidence data; the model adapter does not receive capability execution or authorization APIs.
- Added a deterministic extractive gateway for tests/development only. It returns exact indexed excerpts and their existing evidence IDs; it is not represented as an intelligent production model.
- Added `AnswerGenerationService`: it resolves and hash-checks persisted evidence before calling the gateway, refuses incomplete evidence sets, bounds claim count/length/citations, rejects blank claims, and validates every citation against the verified evidence map using the existing `CitationVerifier`.
- Added explicit result states for no evidence, incomplete evidence, malformed model output, rejected citations and structurally validated citations. The API explicitly does not equate structural citation validity with semantic entailment. No production model provider or paid API was added.
- Added tests for extractive evidence grounding, missing evidence short-circuit, unsupported claims, unknown IDs, malformed/oversized output and empty evidence.
- Verification: all production Kotlin core sources compile with `kotlinc`; all 52 core test methods pass in the local Kotlin reflection-based harness using Kotlin test assertions (not Gradle/JUnit). Android build, Room KSP, and device tests remain unverified because Gradle and the Android SDK are unavailable.
- Next: implement a conservative independent claim-support verifier and connect the answer service to the app's search results, while preserving an explicit distinction between structurally cited and semantically supported claims. Only after those gates should a production model provider be evaluated.


## 2026-12-09 — Conservative claim-support filtering

- Added a deterministic lexical claim-support verifier over the exact persisted passages cited by each model claim. It measures content-term overlap and rejects claims whose numeric values are absent from their cited passages. It does not use model self-evaluation as proof.
- Integrated the support filter after persisted evidence resolution and structural citation validation. Results distinguish unknown/unsupported citations from claims that cite real evidence but have insufficient lexical support.
- Added explicit status semantics: `CITATIONS_AND_LEXICAL_SUPPORT_VALIDATED` means the IDs resolve and key terms overlap; it is not a semantic entailment guarantee. The API and docs state that limitation.
- Added an answer-generation test for an unrelated claim with a structurally valid evidence ID.
- Verification: production Kotlin core compiles; all 53 core test methods pass in the local Kotlin reflection-based harness (not Gradle/JUnit). Android app/Room KSP and device tests remain unverified because Gradle and the Android SDK are unavailable.
- Next: evaluate a real local model runtime on target hardware before selecting a provider, and add semantic contradiction/entailment evaluation fixtures before enabling generated answers in the app.


## 2026-12-09 — Deterministic Evidence Intelligence baseline

- Reconciled the available source snapshot before implementation. The mounted `jarvis-personal-ai.zip` ends at `c78e730` and does not contain the newer Evidence Intelligence commit recorded in the Notion progress summary; GitHub `main` is also still at the earlier source-sync commit. To avoid claiming missing code was present, implementation proceeded from the actual available `c78e730` tree.
- Added `ClaimEvidenceEvaluator` and `RuleBasedClaimEvidenceEvaluator` with four verdicts: SUPPORTED, CONTRADICTED, INSUFFICIENT and AMBIGUOUS.
- Evaluates every retrieved passage, requires at least one cited supporting passage, and detects relevant contradictory passages even when the model omitted them from citations.
- Added deterministic checks for sentence-level explicit negation, selected opposite predicates, numeric conflicts, certainty inflation and explicit historical/current scope mismatch. These are guardrails, not general semantic entailment.
- Tightened lexical support to require one individual cited passage to meet the coverage threshold.
- Integrated the verdict report into `AnswerGenerationService`; structural citation validity, lexical support and evidence-verdict validation remain separate result properties.
- Added nine versioned English regression fixtures and tests for mixed-source ambiguity, omitted contradictions, uncited-only support, and answer-service rejection.
- Verification: pure Kotlin production core compilation passed with `kotlinc`; all 64 core test methods passed in a local reflection harness using Kotlin test assertions (not Gradle/JUnit); `git diff --check` passed.
- NOT VERIFIED: Android Gradle build, Room KSP/schema generation, actual Room migration, Android UI integration and Vivo T3 5G device tests.
- Limitations: paraphrase/synonym inference, entity attribution, coreference, nuanced comparisons, cross-sentence reasoning and Hindi/Hinglish remain unresolved. The small fixture set is handcrafted, not a representative held-out accuracy benchmark. No paid provider, cloud service, model download or persistent runner was added.
- Next: build a held-out human-reviewed evaluation corpus, expand adversarial entity/temporal/paraphrase cases, benchmark a local semantic verifier on the target handset, then wire the verdicts into Android answer UI.


## 2026-12-09 — Evidence Intelligence 2.0 and Android evidence review

- Reconciled the current archive against Git before editing: the supplied ZIP contains local HEAD `c884599` and the working tree was clean after extraction. The source archive was the actual implementation base; the partial `/mnt/data/jarvis-work` directory initially contained only the engineering contract and README, so the archive was restored before code inspection.
- Added `EvidenceTextNormalizer` shared by claim support and evidence evaluation. It normalizes a bounded set of common English paraphrases and Hindi/Hinglish words, handles English/Hindi/Hinglish negation and temporal/certainty markers, and tokenizes combining marks in Devanagari. This is limited lexical normalization, not translation or general semantic reasoning.
- Improved the deterministic evaluator with simple named-entity mismatch filtering, selected subject/predicate comparison reversal checks, Hindi danda sentence boundaries, stricter positive-support coverage and a lower overlap floor only when explicit contradiction patterns fire.
- Added a typed `SemanticEvidenceJudge` contract and `HybridClaimEvidenceEvaluator`. Semantic support is accepted only for cited evidence above an explicitly supplied score threshold; semantic contradiction cannot overturn a deterministic contradiction; mixed evidence remains ambiguous. The model score is uncalibrated, and no production semantic model/runtime is configured.
- Added `evidence-intelligence-v2.tsv` with 31 curated challenge fixtures for paraphrase, Hindi/Hinglish, negation, numeric conflicts, temporal scope, named entities, comparisons, certainty, mixed evidence and unrelated passages. These are engineer-authored synthetic regression cases, not human-reviewed held-out examples. All 31 matched their authored expected verdicts.
- Wired Android search results to `AnswerGenerationService` through `DeterministicExtractiveModelGateway`. The new “Review retrieved evidence” UI shows exact stored excerpts, verdicts, reasons, source names and page/heading locations. The UI explicitly says this is extractive evidence review, not an AI-generated answer. No production model is configured.
- Changed files: `EvidenceTextNormalizer.kt`, `HybridClaimEvidenceEvaluator.kt`, `ClaimEvidenceEvaluator.kt`, `ClaimSupportVerifier.kt`, evaluator/support tests, v2 fixture corpus, `MainActivity.kt`, `README.md`, `docs/IMPLEMENTATION_PLAN.md`.
- Verification: pure Kotlin production core compilation passed with `kotlinc`; all 70 core test methods passed in a local Kotlin reflection runner using Kotlin test assertions (not Gradle/JUnit); 31/31 curated fixtures matched; `git diff --check` passed.
- NOT VERIFIED: Android Gradle build, Room KSP/schema generation, actual Room migration, emulator/device UI test, production semantic-model integration, semantic threshold calibration and Vivo T3 5G latency/memory/thermal/battery benchmark. The current environment has no Gradle executable, Android SDK or attached target device. No paid API, model download, cloud service or external side effect was introduced.
- Next: review the diff, rerun core tests, create a coherent local commit and updated source archive. Then obtain a real Android build/device run before choosing and benchmarking a local semantic model on the Vivo T3 5G.


## 2026-12-10 — Voice milestone 1: on-device push-to-talk

### Scope selected

Implement the first end-to-end voice slice using existing JARVIS capabilities rather than inventing a general assistant response. Recognized speech becomes a query to the existing local document retrieval pipeline; the spoken reply is assembled only from the best retrieved passage and its provenance.

### Changed files

- Added `app/src/main/java/com/jarvis/app/voice/OnDeviceVoiceController.kt` for Android on-device speech recognition and offline TTS selection.
- Added `RECORD_AUDIO` manifest permission and runtime permission handling.
- Added push-to-talk, stop-listening, stop-speaking and interruption controls to `MainActivity`.
- Added `core/.../voice/VoiceSearchResponseFormatter.kt` and focused tests to bound spoken excerpts and include source/page provenance.
- Updated README and implementation plan with delivered and deferred voice scope.

### Behaviour and privacy boundary

- Recognition uses Android's on-device recognizer on API 31+ and fails closed when it is unavailable; it does not fall back to network recognition.
- TTS selects only an installed voice that does not require a network connection and matches the device language. If none exists, results remain visible and the app reports that spoken output is unavailable.
- Starting a new voice capture stops current speech. The Activity cancels recognition and speech when it leaves the foreground.
- Voice is currently local document search plus spoken extractive result, not a production conversational model, multi-turn agent or general phone-control interface.

### Verification

- Pure Kotlin production core compiled with `kotlinc` and the available coroutines runtime.
- Four formatter smoke checks passed: empty result honesty, source/page provenance, excerpt bound and constructor-boundary validation. The JUnit test class itself was not run through Gradle/JUnit.
- `git diff --check` passed after final edits.
- NOT VERIFIED: Android Gradle build, Android API compilation, Room KSP, runtime microphone permission, on-device recognizer availability, offline TTS voice availability, interruption behaviour and Vivo T3 5G UI/device tests. No Gradle executable, Android SDK or connected device is available in this environment.

### Local commit

- `7e330a37f1c76b8d85c8c02368392698a0c3b009` — `feat(voice): add on-device push-to-talk document search` (local only; not pushed).

### Next

1. Build and test on the actual Vivo T3 5G; record recognition/TTS language, latency, memory and battery behaviour.
2. Add explicit language selection and human-reviewed Hindi/English/Hinglish speech evaluation.
3. Connect a real model-backed conversational response and task orchestration before implementing multi-turn context.
4. Only then add streaming turn-taking; evaluate wake-word/background operation separately against Android battery and privacy requirements.


## 2026-12-10 — Local conversational model and voice integration

### Scope

Connect text and push-to-talk voice to a real on-device multi-turn language model through one conversation coordinator, without exposing arbitrary tools or side effects.

### Changed files

- Added `core/conversation/ConversationOrchestrator.kt` with the provider-independent conversation gateway, single turn coordinator, bounded evidence prompt builder and verified-passage mapping.
- Added `ConversationOrchestratorTest.kt` for provenance boundaries, prompt bounds, retrieval orchestration, streamed partial responses and input limits.
- Added `app/model/LiteRtLocalConversationRuntime.kt` using LiteRT-LM, a dedicated single-thread executor, CPU backend, stream collection, reset/cancel and ordered engine/conversation cleanup.
- Added `LocalModelFileStore` to import a user-selected `.litertlm` file into private app storage, fingerprint it and persist the selected model path. No model download or network permission was added.
- Wired text and voice input through the same `ConversationOrchestrator`; generated replies stream into the UI and voice-originated replies are spoken through the offline TTS controller.
- Added local model selection, load status, chat transcript, local context provenance and clear-conversation UI.
- Upgraded Android Gradle Plugin to 8.13.0, Kotlin to 2.3.0, KSP to 2.3.4 and added LiteRT-LM Android 0.18.0.
- Updated README and implementation plan; added `docs/LOCAL_MODEL_RUNTIME.md`.

### Architecture and safety boundary

- The model receives only the user message plus up to four hash-verified excerpts from user-imported documents. Each excerpt is bounded to 900 characters and explicitly marked untrusted.
- LiteRT-LM Engine and Conversation operations are serialized on one dedicated executor. Engine initialization occurs off the UI thread. The CPU backend is a compatibility baseline, not a measured performance choice.
- The model has no tools and cannot perform phone actions. The existing typed capability/action authorization and verification pipeline remains separate.
- The model is user-selected; no weights are bundled or downloaded. A compatible `.litertlm` file is required before conversation is available.

### Verification

- Pure Kotlin production core compiled with the available Kotlin 1.9 compiler and coroutines runtime.
- All 78 core test methods passed in a local reflection harness using Kotlin test assertions (not Gradle/JUnit).
- Four standalone conversation smoke checks passed.
- LiteRT-LM adapter compiled against temporary Android/LiteRT API stubs derived from the official documented API. This does not verify actual AAR compatibility.
- `git diff --check` passed.
- NOT VERIFIED: Gradle dependency resolution, Android APK build, actual LiteRT-LM AAR compilation, Room KSP/schema/migrations, model import and runtime inference, ASR/TTS integration, or Vivo T3 5G performance. This environment has no Gradle executable, Android SDK or attached handset.

### Runtime research

- LiteRT-LM Android Kotlin API documents CPU/GPU backends, `.litertlm` model paths, background initialization and Flow-based streaming multi-turn conversations.
- LiteRT-LM 0.18.0 requires a newer Kotlin metadata reader than the repository's original Kotlin 2.1.10 setup; build plugins were upgraded to Kotlin 2.3.0, AGP 8.13.0 and KSP 2.3.4 as a compatible toolchain set.
- No final model is selected. Qwen3-0.6B is the first small-model benchmark candidate; model card/license and device suitability must be checked by the user before importing.

### Next

1. Run the Android build with Gradle 8.13 and Android SDK 35; fix any real dependency/API/KSP errors.
2. Install on the Vivo T3 5G, import a compatible `.litertlm` model, and verify streaming, follow-up context, cancellation, memory and thermal behaviour.
3. Benchmark CPU versus GPU and at least two candidate models before setting a default.
4. Add context budgeting/compaction and held-out multilingual evaluation.
5. Only then expose typed specialist tools to the task orchestrator under the existing authorization and verification pipeline.


## 2026-12-10 — Estimated conversation context budgeting and compaction

### Scope

Implement the next unblocked item in the local conversational model milestone: prevent multi-turn sessions from growing without bound while preserving the newest complete conversational turns. The LiteRT-LM adapter does not currently expose verified tokenizer/context metadata, so the core uses an injectable UTF-8-based estimate and labels it as a policy heuristic rather than a measured context limit.

### Changed files

- Added `core/conversation/ConversationContextWindow.kt` with an injectable token estimator, configurable session/output/system reserves, complete-turn retention, budget-aware compaction planning and reset/clear state.
- Integrated compaction into `ConversationOrchestrator`; the coordinator serializes turns and resets the model before replaying recent history when the budget would be exceeded. Explicit clear resets both model and coordinator state. Failed or empty generation invalidates tracked context and forces a clean model reset before the next turn, so partial model state is never mistaken for a completed turn.
- Added five context-window tests and two orchestration integration tests covering budget rollover, newest complete-turn retention, untrusted transcript replay, post-compaction accounting, clear, oversized prompts and recovery after a failed model generation.
- Updated README, implementation plan and local runtime documentation.

### Behaviour and limits

- Default policy: 4,096 estimated session tokens, 512 response reserve and 256 system-instruction reserve. These values are configurable and are not read from model metadata.
- The fallback estimator counts UTF-8 bytes in three-byte units. It is deterministic but is not the selected model's tokenizer and must not be presented as an exact token count.
- Compaction retains only whole recent user/assistant turns that fit alongside the current prompt and reserved budget. Prior assistant text is explicitly untrusted conversational context; prior document excerpts are not replayed as evidence. Every new turn performs fresh document retrieval and hash verification.
- The model remains tool-less; this change adds no phone actions, cloud services, downloads or external side effects.

### Verification

- Full platform-independent core production and test sources compiled with the installed Kotlin 1.9 compiler and local coroutines/test libraries.
- All 85 core test methods passed in a local reflection harness using Kotlin test assertions. This is not a Gradle/JUnit run.
- `git diff --check` passed.
- NOT VERIFIED: Android Gradle/AGP/KSP build, actual LiteRT-LM AAR integration, Android Room migrations, model-specific token counts, actual context-window limits, and Vivo T3 5G inference/latency/memory/thermal behaviour. No Gradle executable, Android SDK or connected device is available in this environment.

### Next

1. Run the Android build with Gradle 8.13 and Android SDK 35; fix actual dependency/API/KSP errors.
2. Validate model import, streaming, compaction, reset and cancellation on Vivo T3 5G with a compatible user-selected `.litertlm` model.
3. Replace the fallback token estimate with a model-specific tokenizer/context limit if the runtime exposes one; otherwise benchmark conservative thresholds on-device.
4. Build a human-reviewed held-out English/Hindi/Hinglish evaluation set for speech recognition and answer quality.


## 2026-12-10 — Automated Android build gate

### Selected milestone

The next actionable gate after context compaction is real Android/Gradle verification. The current execution container has JDK 21 but no Gradle executable, Android SDK or attached Vivo T3 5G. Rather than claim a local Android build, add a reproducible GitHub Actions environment to run the repository's actual Gradle/JUnit and Android/KSP compilation.

### Delivered

- Added `.github/workflows/android-ci.yml`, triggered by pull requests targeting `main` and pushes to `main`.
- CI installs JDK 17, Gradle 8.13, Android SDK platform 35 and build-tools 35.0.0.
- CI runs `:core:test` and `:app:assembleDebug`, which exercises the real LiteRT-LM dependency and Room/KSP compilation rather than temporary API stubs.
- Successful builds upload the debug APK; test/build reports are retained for diagnosis. Workflow permissions are read-only.
- Added `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` with acceptance criteria and a device benchmark protocol; updated README and implementation plan.

### Verification

- `git diff --check` passed.
- YAML syntax and GitHub Actions execution have not yet been verified by a hosted workflow run.
- Local Android Gradle build remains NOT VERIFIED: no Gradle executable, Android SDK or connected device is available in this container.
- This commit does not claim Room migration correctness, LiteRT-LM runtime correctness, physical-device inference, or benchmark results.

### Next

1. Review the first Android CI run and fix concrete compile/dependency/KSP failures.
2. Add migration tests and verify the Room schema generated by KSP.
3. Install on the Vivo T3 5G and run the documented model/voice/context-compaction test protocol.
4. Build a human-reviewed held-out English/Hindi/Hinglish evaluation corpus; keep it separate from engineer-authored regression fixtures.


### CI follow-up — Android SDK package setup

- The first hosted run (PR #3, run 48511983890) failed in `Set up Android SDK`. The job log shows `sdkmanager` attempted to install the removed `tools` package and exited with code 1 (`Failed to find package 'tools'`). Gradle and test steps were skipped.
- Upgraded `android-actions/setup-android` from v3 to v4; its current setup no longer requests the deprecated `tools` package. The other workflow actions were also upgraded to Node 24-compatible releases: checkout v7, setup-java v6, setup-gradle v6 and upload-artifact v7.
- The follow-up run passed Android SDK setup and Gradle provisioning, then exposed a separate Kotlin 2.3 coroutine-lock compilation error recorded below.


### CI follow-up — Kotlin 2.3 coroutine-lock compilation

- The first complete toolchain run (run 48512273362) passed Android SDK setup and Gradle 8.13 setup, then failed at `:core:compileKotlin` before tests or Android compilation.
- Exact compiler errors were reported at `ConversationOrchestrator.kt` lines 38, 47 and 64: "Suspension functions can only be called within coroutine body." The affected calls were `model.resetConversation()` and `model.generate(...)` inside `Mutex.withLock`'s non-suspending action lambda.
- Replaced `withLock` with explicit `turnMutex.lock()` plus `try/finally` `unlock()` in both `respond` and `resetConversation`. This retains serialized turn/reset ownership while allowing the gateway's suspend functions to execute in the suspending caller.
- Local Kotlin 1.9 production compilation passed. All 85 core test methods passed in the local reflection harness with the test resources on its classpath; this is still not a Gradle/JUnit run and does not replace the hosted Kotlin 2.3 compile.
- Next: rerun hosted CI; only after `:core:test` passes will `:app:assembleDebug` test actual LiteRT-LM and Room/KSP compilation.


## 2026-12-10 — Cross-tool coding-agent handoff and repository/Notion synchronization

### Goal

Make a fresh clone self-describing so an AI coding assistant in VS Code/GitHub Copilot, Cursor, Claude Code, Gemini or Cline can resume JARVIS without relying on prior chat context or asking the owner to re-explain the project.

### Delivered in the active PR #3 branch

- Added `docs/AI_AGENT_START_HERE.md` as the canonical cross-tool/cross-machine bootstrap: mandatory files, first-session Git/CI inspection, source-of-truth precedence, Notion sync rules, build toolchain, security invariants and current milestone baseline.
- Added tool-native entry points: `CLAUDE.md`, `GEMINI.md`, `.github/copilot-instructions.md`, `.cursor/rules/jarvis.mdc` and `.clinerules/01-jarvis.md`. Each points to the canonical `AGENTS.md` and start-here document rather than duplicating the project spec.
- Strengthened `AGENTS.md` with mandatory bootstrap, Notion/GitHub synchronization, no-TinyFish-for-routine-repo-ops guidance and a refreshed priority order based on the actual current milestones.
- Added the handoff link near the top of README and the implementation plan.
- Confirmed the repository does not currently contain a Gradle wrapper. Until one is added, local builds require Gradle 8.13 installed on PATH; CI provisions the pinned Gradle version.

### CI findings handled in the same active PR

- Hosted run 48512969197 passed Android SDK setup and Gradle provisioning, then failed at `:core:compileKotlin` because `ConversationOrchestrator.kt` imports `kotlinx.coroutines.sync.Mutex` but `core/build.gradle.kts` declared coroutines as `testImplementation` only.
- Promoted `kotlinx-coroutines-core:1.9.0` to `implementation` so production core sources can compile. This is a real build dependency correction, not a test-harness workaround.
- A new CI run is triggered by the branch updates. Check its live status and fix further failures before claiming the Android build gate passes.

### Verification boundary

- GitHub contents API confirmed all new handoff files were created on `feat/android-build-ci`; PR #3 remains open and unmerged.
- Previous hosted runs exposed and documented actual compile/setup failures; the current build after the coroutines dependency correction is not yet verified.
- No local Gradle/Android build or physical-device test was performed in this session.
- No TinyFish was used for repository, GitHub or Notion operations.

### Next task

Inspect the newest CI run for the latest PR #3 head. Get `:core:test` and `:app:assembleDebug` passing, then continue with Room migration tests and Vivo T3 5G acceptance. Keep the Notion project page and this log synchronized with each verified milestone.


## 2026-12-10 — Android CI baseline green; Room migration coverage in progress

### Verified on GitHub

- PR #3 (`ci(android): add reproducible Android build gate`) was merged into `main` at `cef92d85933873f0e21cade5648eeb825c5667ab`.
- PR-head workflow run [48513517294](https://github.com/recscse/jarvis-personal-ai/actions/runs/48513517294) passed the platform-independent core tests and Android debug APK build.
- Post-merge `main` workflow run [48514694168](https://github.com/recscse/jarvis-personal-ai/actions/runs/48514694168) also passed both tasks.
- The cross-tool handoff files are present on `main`; a fresh clone can start from `AGENTS.md` and `docs/AI_AGENT_START_HERE.md`.

### Room migration inspection

- `JarvisDatabase` is schema version 3 and registers migrations 1→2 and 2→3.
- Migration 1→2 creates document source/passage tables and their foreign-key/index definitions.
- Migration 2→3 creates the FTS4 table and backfills existing passages.
- The repository has no checked-in Room schema JSON for historical versions 1 and 2, and the Git history does not provide those historical schema exports. Do not fabricate those snapshots or claim Room MigrationTestHelper schema equivalence.
- Added an Android instrumentation contract test that executes the actual registered migration objects against a version-1 SQLite fixture. It checks preservation of pre-existing data, document row retention, FTS4 backfill/search and expected indexes. This is a migration-SQL/data test, not a substitute for historical Room schema validation.

### Current branch / PR

- Branch: `test/room-migration-coverage`.
- PR: [#5 — Room migration coverage](https://github.com/recscse/jarvis-personal-ai/pull/5).
- Added Android instrumentation dependencies and an API 35 emulator step to Android CI.
- Latest PR workflow run [48517384822](https://github.com/recscse/jarvis-personal-ai/actions/runs/48517384822) is in progress. The Android SDK setup step is still running; the migration test has not executed yet.
- No merge, deployment or release has been performed.

### Next

1. Inspect PR #5 CI and fix any real compile/emulator/test failures.
2. After the migration contract test passes, recover or formally establish the historical Room v1/v2 schema baseline before adding Room schema-equivalence tests.
3. Continue with the remaining device validation on the Vivo T3 5G: SAF persistence, retrieval/evidence, local model import/inference, context compaction/reset/cancellation, push-to-talk and offline TTS.


### PR #4 hosted verification — passed

- Verified current implementation commit `0698786766e3f8d3bea5ea45b5344126c0b8031b` with Android CI run [48517613908](https://github.com/recscse/jarvis-personal-ai/actions/runs/48517613908).
- `:core:test`: **87 tests, 0 failures**.
- `:app:assembleDebug`: passed, including Android/Kotlin, LiteRT-LM and Room/KSP compilation.
- Debug APK artifact `jarvis-debug-apk` uploaded (artifact ID `16391291671`); test/build report artifact `android-build-reports` uploaded (artifact ID `16390441807`).
- This is hosted build/test evidence for the feature branch, not Vivo T3 5G runtime evidence. Room migration execution, actual local model inference, microphone/ASR/TTS behaviour, interruption on device and task records in the installed app remain unverified.
- PR #4 remains open for owner review; no merge was performed.

## 2026-12-10 — Local Gradle/Android build verification; JDK 21 toolchain

- Selected task: verify the build locally with real Gradle/Android SDK and align the toolchain to JDK 21 (the installed JDK; no JDK 17 present).
- Changed: `core/build.gradle.kts` and `app/build.gradle.kts` (JDK 17 -> 21 via `kotlin { jvmToolchain(21) }`; Java source/target 21), `.github/workflows/android-ci.yml` (setup-java 17 -> 21), added Gradle wrapper 8.14.3, committed Room-generated schemas `app/schemas/.../2.json` and `3.json`, ignored local `.codive/` index.
- Commands: `./gradlew --no-daemon :core:test :app:assembleDebug` (Gradle 8.14.3, Corretto JDK 21.0.13, Android SDK 35), run after rebasing onto `origin/main` at `6b5d1a5`.
- Results: VERIFIED locally — 84 core JUnit tests pass (0 failures, 0 errors); Android app compiles with Kotlin 2.3 / AGP 8.13, Room KSP processing succeeds, `app-debug.apk` assembles; the Room migration instrumented-test APK (`:app:assembleDebugAndroidTest`) compiles but was not run on a device here.
- Still NOT VERIFIED locally: hosted CI run on JDK 21, execution of Room migration tests on an emulator/device, PDFBox/LiteRT-LM runtime on real fixtures, on-device run.
- Next: confirm the hosted Android CI gate on JDK 21, then continue priority 1 (local FTS retrieval and evidence-grounded answers).

## 2026-12-10 — CI: enable KVM for emulator migration tests

- Finding: hosted runs 48518890637 and 48521745031 passed core tests and `assembleDebug` but failed at the Room migration instrumentation step: "Software CPU emulation (-accel off) is not supported. A hardware CPU accelerator is required".
- Changed `.github/workflows/android-ci.yml`: enable KVM via udev rule before `android-emulator-runner`; headless emulator options; build with the repository Gradle wrapper (8.14.3) instead of a pinned Gradle 8.13; renamed the JDK step to match its JDK 21 setting.
- Verification: pending the hosted run triggered by this push; record its result before claiming the migration gate passes.

## 2026-12-10 — First on-device install; edge-to-edge inset fix

- Installed the debug APK from `main` (`ec11672`) on the target phone (vivo V2334, MediaTek MT6886, Android 16 / API 36, ~7.6 GB RAM). App launched without crash (cold display 1.4 s); UI reported "Offline voice ready (en-US)". No model imported yet, so model, chat and voice turns remain NOT VERIFIED on device.
- Bug found on device: with targetSdk 35 on Android 15+, the app is drawn edge-to-edge and the title overlapped the status bar while bottom text ran under the navigation bar.
- Fix: call `enableEdgeToEdge()` and apply `safeDrawingPadding()` (system bars + display cutout + IME) to the home screen scroll container in `MainActivity.kt`.
- Verification: `./gradlew :app:assembleDebug` passed; reinstalled on the device and confirmed by screenshots that the title clears the status bar and content ends above the navigation bar.

## 2026-12-10 — Assistant architecture docs, runtime settings and performance logging

- Selected task: give every coding assistant a durable design to work from, remove hardcoded model settings, and make on-device performance measurable.
- Added `docs/ARCHITECTURE.md` (target system, Built/Partial/Planned status, reasoning loop, capability contract, lock-screen tiers, laptop companion, configuration rules), `docs/DECISIONS.md` (D-001…D-007; D-004 OTP access is **pending owner decision**), `docs/MODEL_TRAINING.md` (what the owner trains, data format and rules, evaluation targets, deployment to phone).
- Updated `AGENTS.md` (bootstrap reading list; configuration-over-hardcoding and numbers-only logging invariants), `docs/AI_AGENT_START_HERE.md` (JDK 21, Gradle wrapper, current baseline), `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` (benchmark protocol, results table, checked items), `docs/LOCAL_MODEL_RUNTIME.md`, `docs/IMPLEMENTATION_PLAN.md`, `README.md` (stale JDK 17 / Gradle 8.13 references).
- Code: added `ModelRuntimeSettings` (backend CPU/GPU, sampling, response limit, persona) and made `LiteRtLocalConversationRuntime` use it; added `JarvisPerf` logs for model load and generation timing (numbers only).
- Verification: `./gradlew :app:assembleDebug` passed; APK installed on the target phone. Qwen3-0.6B `.litertlm` (litert-community, Apache-2.0, SHA-256 c5f39b41…f2108, verified against the publisher's hash) copied to the phone's Downloads. Model load and generation on device: pending owner selecting the file in the app (NOT VERIFIED yet).
- Next: record the first device benchmark row; then tool-call schema export and scoring harness (MODEL_TRAINING §7), then the first real capability (open app).

## 2026-12-10 — First on-device model run; hands-free conversation mode; voice and speed fixes

- Device: vivo V2334 (MT6886), Android 16. Model: Qwen3-0.6B `.litertlm` (SHA-256 c5f39b41…), CPU backend.
- Bug found and fixed: screen rotation/resize recreated `MainActivity`, starting a second and third concurrent model load (3 engines, 35–73 s loads, swap use). Fix: `android:configChanges` for orientation/size/layout/density/uiMode (Compose handles these). Verified: rotating no longer recreates the activity; one load, 2.3 s warm.
- Measured: thinking mode TTFT 8.8 s, 3.3 chars/s, 62.6 s total; with Qwen3 `/no_think`, 18.2 chars/s, 20.4 s total (5.5× faster). `ModelRuntimeSettings.userTurnSuffix` now defaults to " /no_think" (configurable). TTFT ~7.8 s remains too slow; GPU backend now selectable in-app for measurement (`uses-native-library` OpenCL entries added).
- Prompt fix: with no document evidence, the prompt now tells the model to answer from general knowledge and not mention documents (it previously appended "Available documents do not provide enough evidence" to general answers). New core test; 88 core tests pass.
- Voice: `VoiceSettings` (preferred voice locales en-GB > en-IN > en-US, preferred voice name, rate 0.95, pitch 0.92, end phrases, silence limit, greeting/farewell). Voice selection now ranks installed offline voices by locale preference, quality and latency; installed voices are logged under `JarvisVoice` (names only). The phone has no en-GB offline voice installed; en-IN selected.
- New hands-free conversation mode: one tap → greeting → listen → answer aloud → listen again, ending on an end phrase ("stop", "bye", …), repeated silence, error or Stop. Recogniser "busy" after a no-speech result is treated as transient and relistening is delayed. Verified on device: greeting, listening, recognition of "bye" and spoken farewell.
- Decision D-008 recorded: owner prioritises always-on wake word.
- NOT VERIFIED: multi-turn spoken conversation quality, Hindi/Hinglish recognition, GPU backend, battery over time.
- Next: wake word "Hey JARVIS" (foreground service), then tool calling with first capabilities (open app, search imported files by voice), then OTP per D-004 once decided.

## 2026-12-11 — "Hey JARVIS" wake word in a visible microphone foreground service

- Selected task: the next voice milestone named in the previous entry and decision D-008 — listen for "Hey JARVIS" without a tap, through a visible microphone foreground service, on-device only, no audio stored, opt-in until battery is measured.
- Acceptance criteria: (1) wake phrase detection is deterministic, configurable and unit-tested, including Hindi/Hinglish and false-wake cases; (2) listening runs only in a `microphone`-type foreground service with a persistent notification and a Stop action; (3) wake listening never competes with JARVIS's own recogniser or hears its spoken reply; (4) a command spoken with the name ("Hey JARVIS, what time is it") goes straight through `CentralTaskEntry`, a bare wake starts hands-free conversation; (5) never opens over the lock screen; (6) failure, permission removal, repeated recogniser errors and user stop turn the feature off visibly; (7) logs contain counts only.
- Engine choice: the existing on-device Android `SpeechRecognizer` loop, matched by a pure-Kotlin `WakePhraseMatcher`. No new dependency, model file or download. This is battery-heavier than a dedicated keyword-spotting model; a low-power engine needs owner approval to bundle model weights (see pending D-009).
- Changed:
  - `core/.../voice/WakePhraseMatcher.kt` (new): `WakeWordSettings` (names incl. ASR misspellings and Devanagari, leading greetings, timing/back-off limits, validated) and `WakePhraseMatcher` (name must open the utterance after at most two greetings; returns the trailing command; checks all recogniser alternatives).
  - `core/.../voice/WakePhraseMatcherTest.kt` (new, 11 tests).
  - `app/.../voice/WakeWordService.kt` (new): microphone foreground service; restart loop with exponential error back-off and give-up; stale-callback session tokens; on wake hands off to the visible UI, else opens the app only with user-granted "display over other apps" access and an unlocked screen, else posts a "tap to talk" notification; resumes listening after a 30 s handoff timeout.
  - `app/.../voice/WakeWordCoordinator.kt` (new): main-thread, in-process handoff; the wake command stays in memory only (not in an Intent extra).
  - `MainActivity.kt`: wake toggle (requests microphone + notification permission), optional "open when called" permission, wake handling (deferred while the model is loading), single derived voice-activity flag that pauses wake listening while JARVIS listens, thinks about a spoken turn or speaks.
  - `AndroidManifest.xml`: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MICROPHONE`, `POST_NOTIFICATIONS`, `SYSTEM_ALERT_WINDOW` (user-granted only), service declaration, `launchMode="singleTask"` so a wake never creates a second activity (which would load a second model).
- Commands (JDK 21.0.13 Corretto, Gradle wrapper 8.14.3, Android SDK 35): `./gradlew --no-daemon :core:test :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug`; `git diff --check`.
- Results: VERIFIED locally — 99 core JUnit tests pass (88 existing + 11 new, 0 failures); debug APK and Room migration test APK compile; Android lint 0 errors (remaining warnings are pre-existing or KTX style); diff check clean. A lint `InlinedApi` warning for the microphone service type was fixed (gate on API 30).
- NOT VERIFIED: anything on the phone — no device was attached in this session. Still to test on the vivo V2334: wake recognition rate and false wakes in quiet/noisy rooms, English/Hindi/Hinglish wake phrases, recogniser start beeps, microphone handoff timing (400 ms), behaviour with the screen off and under Vivo background restrictions, opening from background with overlay access on Android 16, lock-screen notification-only path, battery drain per hour. Hosted CI for this branch not yet run.
- Next: run the wake-word device checklist in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` and record battery per hour; then tool-call schema export from capability manifests and the first real capability (open app / search imported files by voice).

## 2026-12-11 — Specification: tools, routing and owner-trained phone micro-models

- Selected task: owner asked for a complete build spec for small self-trained models that run the phone and answer questions about it, alongside the Qwen brain.
- Added `docs/SPECIALIST_MODELS_SPEC.md`: turn flow; `ToolSpec`/`ArgSpec` extension of `CapabilityManifest`; tool-schema export as the single source of the tool list; tool-call wire format and strict parser; v1 tool catalogue (Batch A phone info: time, date, battery, storage, network, next alarm, today's events; Batch B phone control: open app, alarm, timer, torch, settings pages) with executors, independent verification levels, lock tiers and replies; rule-first router; microGPT architecture (char-level incl. Devanagari, ~0.85 M params), `.jmm` weights format, pure-Kotlin runtime with golden-logits test; synthetic data generation, owner-written blind held-out set, training/eval scripts and adoption thresholds; privacy rules; phased delivery P1–P8.
- Decisions: D-010 (decided, owner direction) and D-011 (pending: training code location). Note: D-009 is defined on branch `feat/wake-word-foreground-service`; both branches append to `docs/DECISIONS.md`, so the second merge needs a trivial conflict resolution.
- Updated: `AGENTS.md` (reading list, priority 2 pointer), `docs/ARCHITECTURE.md`, `docs/MODEL_TRAINING.md`, `docs/IMPLEMENTATION_PLAN.md`.
- Verification: documentation only; no code changed. `git diff --check` clean.
- Next: spec phase P1 (tool contract, parser, schema export) on a focused branch.

## 2026-12-11 — Spec phase P1: tool contract, strict parser, schema export, reply composer

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P1 (owner request). Branch `feat/tool-contract-p1`, based on `docs/specialist-models-spec`.
- Acceptance criteria (spec §11 P1): parser rejects every malformed case in a table-driven test; export deterministic and checked against a committed golden file; manifest/spec consistency enforced; a parsed call runs through the existing `ActionExecutionPipeline`.
- Added in `core/src/main/kotlin/com/jarvis/core/tools/`:
  - `ToolSpec.kt` — `ArgSpec`, `ArgType`, `ToolDomain`, `LockTier`, `ToolSpec` with invariants (manifest args = declared args, required set matches, consequential ⇒ approval, name formats, `ok`/`requested` template present).
  - `ToolRegistry.kt` — unique names/IDs, `asCapabilityRegistry()` for the pipeline, `only()` to expose just tools that have executors; `ToolCall` (Invoke / RouteToConversation / Clarify); `toActionProposal()`.
  - `ToolCallParser.kt` — strict wire-format parser with a dependency-free JSON reader (objects, strings, integers, booleans; no arrays/null/fractions/duplicate keys/deep nesting/trailing text; ASCII digits only), per-type argument normalisation (`6:05` → `06:05`), rejection reason codes for numbers-only logging.
  - `ToolSchemaExporter.kt` — deterministic export + `tools_hash` (SHA-256 of canonical tools array); excludes replies, permissions and postconditions.
  - `ReplyComposer.kt` — replies from verified results only; INCONCLUSIVE never uses the success template; PERSONAL tools use the locked template while locked; missing placeholders degrade to safe generic lines.
  - `JarvisToolCatalog.kt` — v1 declarations (7 phone-info, 5 phone-control tools). Declared ≠ callable: no executors exist yet.
- `core/build.gradle.kts`: `exportToolSchema` task → `core/build/tool-schema/jarvis-tools-v1.json`; golden copy committed in `core/src/test/resources/tool-schema/` (tools_hash `1c9fbce0…bd0d`).
- Spec correction: clarify now carries the tool (`{"tool":"set_alarm","clarify":"time"}`); a bare `{"clarify":…}` could not say which tool needed the argument.
- Tests: 26 new (parser 9, spec/catalogue 6, exporter 4, composer + pipeline integration 7).
- Commands (JDK 21.0.13, Gradle wrapper 8.14.3): `./gradlew --no-daemon :core:exportToolSchema :core:test :app:assembleDebug`.
- Results: VERIFIED locally — 114 core tests pass (88 existing + 26 new), 0 failures; app debug APK still builds. Nothing is wired into the app yet, so there is no device-visible change.
- Next: P2 — Batch A phone-info executors/verifiers in `app`, `RuleRouter`, routing inside `CentralTaskEntry`.

## 2026-12-11 — Spec phase P2: phone-information tools, rule router, tool turns in CentralTaskEntry

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P2 (owner request). Branch `feat/phone-info-tools-p2`, based on `feat/tool-contract-p1`.
- Acceptance criteria (spec §11 P2): Batch A questions answered end-to-end through task → plan → journal → execute → verify in English/Hindi/Hinglish; non-matching input still reaches the conversation model; locked-tier redaction tested; tool turns work without a model loaded.
- Core:
  - `routing/TurnRouter.kt` — `RouteDecision`, `TurnRouterStage`, `TurnRouter`, `RoutingSettings` (validated fillers, 160-char rule limit), `RuleRouter` (whole-utterance matching after filler stripping; only tools in the given registry; required-argument gaps → Clarify), `normalizeUtterance`.
  - `routing/DefaultToolRules.kt` — phrasing rules for the 7 phone-info tools in English, Hindi and Hinglish; calendar day extraction (tomorrow/kal/कल).
  - `orchestration/CentralTaskEntry.kt` — optional router, `ToolBinding`s and lock-state provider; one shared single-step task helper now used by both conversation and tool turns (conversation messages unchanged); new results `PermissionRequired` and `Clarification` (no task created, nothing runs); `Completed`/`NotCompleted` carry `toolName`; `routesToTool()`; tool failures reply with the composer's safe text; approval-requiring tools cannot run (no approval UI yet).
  - `domain/Task.kt` — `StepType.INVOKE_TOOL` (persisted by name; no Room migration).
  - Catalogue: singular `ok_one` reply for calendar (replies are not in the export; tools_hash unchanged).
- App:
  - `tools/PhoneInfoTools.kt` — executors and independent range/plausibility verifiers for get_time, get_date, get_battery, get_storage, get_network, get_next_alarm, get_today_events (READ_CALENDAR checked before any task; titles capped and never logged; the Room journal does not persist tool output — checked).
  - `MainActivity.kt` — router + bindings wired; tool turns run without a loaded model and never set `modelBusy` (only the model runtime clears it); replies labelled "Phone information · read from Android and verified"; permission request and clarification handling; voice button usable without a model.
  - Manifest: `ACCESS_NETWORK_STATE` (normal; no INTERNET permission), `READ_CALENDAR` (runtime, requested on first calendar question).
- Tests: 15 new (rule router 9 incl. negatives such as "how does a lithium battery work", "what time is it in London", "kal ke liye ek short plan banao"; entry 6: durable verified tool turn without model, unverified value not reported as success, executor exception → failed turn, missing permission → no task/no dispatch, locked redaction, unbound/conversational fallback).
- Commands (JDK 21.0.13, Gradle wrapper 8.14.3, SDK 35): `./gradlew --no-daemon :core:test :app:assembleDebug :app:lintDebug`.
- Results: VERIFIED locally — 129 core tests pass, 0 failures; debug APK builds; lint 0 errors, no warnings in new files.
- NOT VERIFIED: everything on the phone (no device attached) — see the P2 checklist in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`. Hosted CI for this branch not yet run.
- Next: P3 — phone-control tools (open_app, set_alarm, set_timer, torch, open_settings) with clarify flow and app-name resolver.

## 2026-12-11 — Spec phase P3: phone-control tools, clarify follow-up, app-name resolver

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P3 (owner request). Branch `feat/phone-control-tools-p3`, based on `feat/phone-info-tools-p2`.
- Finding that shaped the design: an INCONCLUSIVE verification leaves the step OUTCOME_UNKNOWN and the task BLOCKED, so P2's tool path would have replied "Sorry, I couldn't do that." after Android had actually opened an app. P3 adds an explicit `Requested` outcome with honest wording, keeps the durable unknown-outcome record, and never replays it.
- Core:
  - `routing/SpokenValueParsers.kt` — `SpokenTime` (am/pm, subah/dopahar/shaam/raat, saade/sawa/paune, noon/midnight, Devanagari digits; hour without am/pm = next occurrence after now) and `SpokenDuration` (units in three languages, half an hour/aadha ghanta, dedh ghanta; ≤ 24 h) with `describe()`.
  - `tools/AppNameResolver.kt` — exact → unique prefix → unique containment → small edit distance; Devanagari/nickname aliases as configuration; ambiguity returns up to three options, never an arbitrary pick.
  - `routing/DefaultToolRules.kt` — control rules (set_alarm, set_timer, torch, open_settings, open_app last; app names limited to 3 words so sentences are not treated as apps); rules now receive the regex match (`slot` group) and may decline with null.
  - `orchestration/CentralTaskEntry.kt` — `ToolBinding.prepare` (resolve against the device before any task: Ready / Clarify / Decline); in-memory clarify follow-up with timeout and cancel phrases (`ClarificationSettings`); new results `Requested` and `Declined`; documented side-effect convention (executor CONFIRMED = Android accepted; verifier decides VERIFIED / INCONCLUSIVE / NOT_VERIFIED).
  - `tools/ReplyComposer.kt` — failed tools may use a specific template via `reply_key` (e.g. "no_torch"); catalogue gains `no_clock`, `no_torch`, `busy` replies and clearer timer wording (replies are not exported; tools_hash unchanged).
- App: `tools/PhoneControlTools.kt` — open_app (launcher apps only, resolver in prepare; INCONCLUSIVE — no usage access requested), set_alarm (`AlarmClock.ACTION_SET_ALARM`, skip UI; verified by reading `AlarmManager.nextAlarmClock` for up to 3 s, else INCONCLUSIVE), set_timer (`ACTION_SET_TIMER`; INCONCLUSIVE, no read-back API), torch (`CameraManager.setTorchMode`; verified via `TorchCallback` within 1.5 s), open_settings (public Settings intents; INCONCLUSIVE). `MainActivity` handles `Requested` ("Request sent to Android · result not independently confirmed") and `Declined`. Manifest: `SET_ALARM` (normal) and a launcher-only `<queries>` entry (no QUERY_ALL_PACKAGES).
- Tests: 14 new (spoken time/duration tables, alarm/timer/torch/settings/app routing, clarification on missing time, resolver cases incl. Devanagari/typos/ambiguity, clarify answer completes alarm, cancel/expiry/unrelated-turn clearing, INCONCLUSIVE → Requested with OUTCOME_UNKNOWN step, unconfirmed dispatch → Requested without verifier, prepare decline/ask/answer, specific failure reply). Two bugs caught by them and fixed: missing named group threw instead of returning null; "half an hour" was counted as 90 minutes.
- Commands (JDK 21.0.13, Gradle wrapper 8.14.3, SDK 35): `./gradlew --no-daemon :core:test :app:assembleDebug :app:lintDebug`.
- Results: VERIFIED locally — 143 core tests pass, 0 failures; debug APK builds; lint 0 errors, no warnings in new files.
- NOT VERIFIED: everything on the phone (no device attached) — P3 checklist in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`; in particular whether the Vivo clock app honours skip-UI alarms/timers.
- Next: device validation of P2/P3; then P4 — pure-Kotlin micro-model runtime with golden-logits test (needs no training data yet). P5 training scripts wait on D-011.

## 2026-12-11 — Merge conflicts with main after the wake-word merge (PR #6)

- Cause: `main` gained the wake-word feature (PR #6) while the spec, P1, P2 and P3 branches were open; all of them touched `docs/DECISIONS.md` and `docs/ENGINEERING_LOG.md`, and P2/P3 also touched `MainActivity.kt`, `AndroidManifest.xml` and the device checklist.
- Resolution (merge commits, no force-push, chained spec → P1 → P2 → P3): kept both sides everywhere — D-009 before D-010/D-011, entries in date order, wake-word permissions plus tool permissions, wake-word UI plus the tool description text, both device checklists.
- One behaviour adaptation: `handleWake` previously refused every wake command without a loaded model; a wake command that routes to a phone tool ("Hey JARVIS, battery kitni hai") is now answered without the model, like a typed or tapped tool turn.
- Results: VERIFIED locally on the merged P2 — 140 core tests (129 + 11 wake), debug APK, lint 0 errors; merged P3 — 154 core tests, debug APK, lint 0 errors.
- NOT VERIFIED: wake word + tools together on the phone.

## 2026-12-11 — Spec phase P4: pure-Kotlin micro-model runtime, `.jmm` format, golden test, importer

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P4 (owner request). Branch `feat/micro-runtime-p4`, based on `feat/phone-control-tools-p3`.
- Core (`core/.../micro/`, no new dependencies):
  - `JmmFormat.kt` — `JmmReader` (strict validation, coded `JmmException`s incl. TOOLS_HASH_MISMATCH), `JmmWriter`, `JmmArch` (tensor slots), `MicroVocab` (character vocabulary with required specials). Exact format rules written into spec §6.3.
  - `MiniJson.kt` — minimal strict JSON reader for headers (duplicate keys, trailing data and deep nesting rejected).
  - `MicroGptRuntime.kt` — nanoGPT-style forward pass (pre-LayerNorm, causal attention with per-layer KV cache, erf or tanh GELU, tied or untied head), greedy generation for `<bos>text<sep>` → `<eos>` with statuses (COMPLETE, MAX_LENGTH, CONTEXT_FULL, INVALID_TOKEN, INPUT_REJECTED, CANCELLED) and mean/min token probability as confidence.
  - `MicroModelSettings.kt` — limits and thresholds as configuration; `useForRouting = false` until P6 evaluation.
  - `BenchmarkMicroModel.kt` — `MicroAlphabet.V1` (192 symbols) and a deterministic random-weight model at the full v1 size (850,688 parameters) for on-device timing; Gradle task `:core:writeBenchmarkMicroModel` writes f32 (3.4 MB) and int8 (0.9 MB) files to `core/build/micro/` (never committed).
- Golden test: `core/src/test/resources/micro/golden_reference.py` (PyTorch 2.14, full-sequence `scaled_dot_product_attention`) produced `golden_logits.json` for two cases (2 layers/2 heads/erf/biases/tied; 1 layer/4 heads/tanh/no biases/untied, Devanagari input). Weights come from an integer hash re-implemented in the Kotlin test, so no weights are committed. The Kotlin KV-cache decoder matches every position: max |Δlogit| 7.0e-7 and 5.1e-7 (limit 1e-4); greedy tokens identical. int8 per-row quantisation: max |Δlogit| 0.013 / 0.015. The script is test tooling, not training code; D-011 (training code location) is untouched.
- App: `model/MicroModelStore.kt` — document-picker import into `files/micro/<name>.jmm` (≤ 32 MiB), SHA-256 recorded, refuses unknown names and tools_hash mismatches, then loads once and times a fixed probe generation; logs `JarvisPerf event=micro_load …` / `event=micro_generate …` with numbers only. `MainActivity` gains an "Import .jmm micro-model" section. Imported models do not route commands.
- Tests: 21 new (golden f32 + int8 + encoding + erf, 8 reader/format cases with every refusal code, 7 generation control-flow cases with a constant model, settings validation, alphabet coverage, benchmark size/determinism).
- Commands (JDK 21.0.13, Gradle wrapper 8.14.3, SDK 35): `./gradlew --no-daemon :core:test :core:writeBenchmarkMicroModel :app:assembleDebug :app:lintDebug`.
- Results: VERIFIED locally — 175 core tests pass, 0 failures; debug APK builds; lint 0 errors (two warnings in the new store mirror existing `LocalModelFileStore` patterns). Desktop JVM, cold JIT, full-size model: f32 load 124 ms / 40-char generation 219 ms; int8 load 14 ms / generation 67 ms (second run, JIT warmer) — the runtime dequantises int8 to float32, so speed differences are warm-up, not maths.
- NOT VERIFIED: load/generation time on the phone against the spec targets (load < 100 ms, generate < 50 ms) — P4 checklist in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`. If the phone misses the target, next steps are row-blocked matrix loops and caching the prompt prefix, measured before any change.
- Next: device timing; then P5 (data generator, `train_micro.py`, `evaluate.py`, `.jmm` export) once the owner decides D-011.

## 2026-12-11 — Spec phase P5: micro-model training pipeline (`training/`)

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P5 (owner request). Branch `feat/training-pipeline-p5`, based on `feat/micro-runtime-p4`.
- Decision D-011 recorded as decided by the owner (2026-12-11): scripts, templates and tiny fixtures live in `training/`; datasets, held-out sets, checkpoints and weights never enter the repository. `.gitignore` now ignores `training/out/`, `*.jmm`, `*.pt`.
- Python (`training/`, PyTorch only):
  - `generate_dataset.py`: deterministic per seed, with 12 tool templates (en / Hinglish / Hindi), negatives, slot values and ASR noise. It generates times (am/pm, subah/shaam/raat/dopahar, saade/sawa/paune, Devanagari digits) and durations; outputs are canonical tool calls; ~20% are Qwen negatives and ~10% are other-domain commands labelled Qwen. It drops conflicting labels and splits dev by input hash. `train_data_version` hashes the templates, generator, seed, count and `tools_hash`.
  - `train_micro.py`: nanoGPT-style model whose parameter names are the `.jmm` tensor names. Loss is computed only on output tokens; AdamW with warm-up and cosine decay; early stop on dev exact-match.
  - `export_jmm.py`: writes f32 and int8 `.jmm` files plus a golden-logits fixture.
  - `evaluate.py`: §7.4 metrics overall and per language, fallback-to-Qwen semantics for low-confidence or unparsed output, comparison with the rule router, `--model` domain scoping, and an ADOPT / DO NOT ADOPT verdict.
  - `jarvis_micro/`: shared helpers, model and `.jmm` writer/reader. `README.md` gives the step-by-step workflow.
- Kotlin (`core/.../micro/`):
  - `ToolCallJson` (canonical tool-call text).
  - `MicroPredictMain`: Gradle `:core:microPredict` runs the app's own runtime + `ToolCallParser`, or `RuleRouter`, over a cases file.
  - `VerifyMicroModelMain`: Gradle `:core:verifyMicroModel` checks an exported model against its PyTorch fixture to 1e-4.
  - Gradle path properties resolve from the repository root via `providers.gradleProperty`; `project.findProperty("model")` returned a Gradle internal object.
- One definition, checked from both sides: `training/fixtures/` (alphabet, `normalizeUtterance` cases, canonical tool-call texts) is asserted by the Kotlin `TrainingParityTest` and by the Python tests; the tool list is the committed schema export.
- Finding: PyTorch's default of 10 CPU threads was 100–250× slower than 1 thread for these tiny models on this machine; full-size step (batch 256) was 11.7 s / 4.5 s / 3.9 s at 1 / 2 / 4 threads. `--threads` defaults to min(4, cores).
- End-to-end proof run (synthetic data only; not an adoption run):
  - Generation: phone-info seed 1, 30,000 examples → 28,944 train / 1,056 dev, 5,153 unique inputs, 0 conflicts. Phone-control: 28,696 / 1,304, 12,233 unique.
  - Training: full v1 size (850,688 parameters), batch 64, 900 steps (~2 epochs), 32 min on CPU. Best dev exact-match 0.95.
  - Kotlin verify on the trained export: max |Δlogit| 8.3e-6 → OK.
  - Scoring with the app's code on the synthetic dev split, int8 model, `--model phone-info`: exact 0.955, malformed 0.000, not-mine 0.966, wrong execution 0.039, coverage 0.944, precision 0.927. Rule router: coverage 0.384, precision 1.000. Verdict: DO NOT ADOPT. Wrong confident answers (date↔time, "battery kaise kaam karti hai" → get_battery) show the short run is undertrained; the gate works as designed.
- Tests: Python 23 (parity, parser-equivalent rejections, generator determinism/validity/split/language coverage for both models, `.jmm` f32/int8 round-trip, model layout and size, training smoke + export, evaluation metrics and domain scoping); Kotlin +5 (`TrainingParityTest`).
- Commands: `python -m pytest training/tests -q`; `./gradlew --no-daemon :core:test :app:assembleDebug :app:lintDebug`.
- Results: VERIFIED locally. Python 23 passed. Core 180 tests, 0 failures. Debug APK builds. Lint 0 errors.
- NOT VERIFIED:
  - Owner's held-out set: none exists yet.
  - A full-length training run (spec: 5–20 epochs, batch 256).
  - Phone-control training.
  - Anything on the phone.
  - Python tests do not run in hosted CI (CI runs Gradle only).
- Next (P6, owner): write the held-out sets outside the repository, extend templates, train full runs for both models, adopt only on ADOPT. Then wire the confident micro-model stage into `TurnRouter` behind `MicroModelSettings.useForRouting`.

## 2026-12-11 — Spec phase P6 (engineering part): adoption gate and micro-model routing stage

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P6 (owner request). Branch `feat/specialist-adoption-p6`, based on `feat/training-pipeline-p5`.
- What P6 needs from the owner and cannot be done by an assistant (spec §7.2): a blind held-out set in the owner's own phrasing (300+ per model, 100+ not-mine, all three languages), template extensions, full training runs. None exists yet. This entry covers everything else, so that adopting a good model is safe and a weak one cannot be adopted.
- Design finding: `CentralTaskEntry.routesToTool` is synchronous and called from Compose UI state (`MainActivity` button `enabled`), so it must never run a model. It stays rules-only; a new suspending `routesToToolIncludingSpecialists` and `submit` run the micro stage on `Dispatchers.Default`, with a one-entry cache so preview + turn cost one inference. `askJarvis` previews off the main thread before deciding whether the conversation model is required, so `modelBusy` stays correct for model-claimed tool turns.
- Core:
  - `micro/MicroRouter.kt` — `MicroSpecialist` and `MicroRouter`. It runs after rules; each specialist gets normalised text, and a proposal is used only when complete, confident, parser-accepted against callable tools and in the specialist's own domain. Calls are serialised. A counts-only `MicroRouteEvent` is emitted per inference.
  - `micro/JmmFormat.kt` — optional `adoption` header record (`JmmAdoption`), parsed strictly and writable for tests.
  - `micro/MicroModelSettings.kt` — `useForRouting` replaced by `AdoptionThresholds` and `adoptionProblem(file)`, which re-checks every §7.4 threshold, the case minimums and the per-language minimums on the device.
  - `orchestration/CentralTaskEntry.kt` — `specialistRouter` / `specialistDispatcher`; `fullRoute` = rules → specialists → conversation.
  - `:core:microPredict` records `model_sha256` per prediction and prints the app's adoption verdict.
- Training: `training/adopt.py` writes `<model>-adopted.jmm` with the record only if all of these hold: the report says ADOPT; it was scored with `--model` for this specialist; the SHA-256 of the scored file matches; there are 300+ cases, 100+ not-mine and 30+ in each language. `evaluate.py` records `model_sha256` and cases per language. README steps 6–7.
- App:
  - `MicroModelStore`: the adoption status is stored at import; every import starts switched off; `setEnabled` refuses non-adopted models.
  - `loadSpecialists()` re-verifies the SHA-256, tools_hash and adoption on every load and switches off anything that fails.
  - `MainActivity`: a per-model "Use … for commands" switch, the router rebuilt off the main thread, and the wake command lets micro-models try before asking for the conversation model. Logs `JarvisPerf event=micro_route model= status= outcome= ms=` only.
- Tests:
  - Kotlin +10: router accept/clarify/fall-through codes, callable-only, input limits; adoption round-trip and every threshold refusal; entry uses the specialist only after rules, with one inference for preview + turn, and ignores unconfident or other-domain output.
  - Python +7: adopt writes the record and keeps the weights; refuses six kinds of weak or mismatched evidence.
  - Cross-language: a Python-adopted file loads in Kotlin `JmmReader` and passes `adoptionProblem`; the unadopted original is refused. These were throwaway files in the session scratchpad, not committed.
- Commands: `./gradlew --no-daemon :core:test :app:assembleDebug :app:lintDebug`; `python -m pytest training/tests -q`.
- Results: VERIFIED locally. 190 core tests, 0 failures. 30 Python tests pass. Debug APK builds. Lint 0 errors (new warnings are KTX-style only).
- NOT VERIFIED:
  - Any adopted model: the owner's held-out sets and full training runs do not exist yet.
  - Micro routing latency on the phone.
  - Everything on the device (P6 checklist).
- Next (owner): follow `training/README.md` steps 1–7 for phone-info, then phone-control. Next engineering phase after adoption evidence: P7 constrained decoding.

## 2026-12-11 — Spec phase P7: constrained decoding

- Selected task: `docs/SPECIALIST_MODELS_SPEC.md` phase P7 (owner request). Branch `feat/constrained-decoding-p7`, based on `feat/specialist-adoption-p6`.
- Core:
  - `micro/ToolCallGrammar.kt` — a prefix automaton over exactly the canonical tool-call texts of the given domains' tools:
    - the route, clarify and invocation forms;
    - optional-argument subsets in schema order;
    - typed values: free text, enum, `HH:mm`, bounded integers without leading zeros, and booleans.
  - The automaton has no dead ends: every allowed prefix can still be completed.
  - `MicroGptRuntime.generate(…, grammar)` takes the most likely token the grammar allows. `<eos>` is allowed only after a complete call. If nothing is allowed, generation ends with `INVALID_TOKEN`. Confidence uses the chosen token's probability under the full, unmasked softmax, so masking cannot make a bad guess look confident.
  - `MicroModelSettings.constrainedDecoding` defaults to true.
  - `MicroSpecialist.of(…, callable)` limits each specialist to the callable tools of its own domain. `MicroModelStore.loadSpecialists(callable)` and `MainActivity` pass the callable registry.
  - `:core:microPredict` decodes with the model's domain grammar; `-Pconstrained=false` turns it off for comparison.
- Bugs found by the random-walk test and fixed before commit, both of which would otherwise have stalled decoding with `INVALID_TOKEN`:
  - a `0` first digit was allowed for durations, whose minimum is 1;
  - a space was allowed as the last character a free-text value has room for.
- Tests (+9 Kotlin):
  - Every fixture canonical call is accepted. 20 invalid forms are rejected.
  - The domain filter holds, and only `}` is allowed after an argument-free tool's `args:{`.
  - 3,000 seeded random walks over the V1 alphabet all produce parser-accepted canonical text.
  - With an untrained (random-weight) model, constrained output always parses: 6 of 6 parsed with the grammar, 0 of 6 without.
  - Constant-model tests: the full-softmax confidence is low, and `INVALID_TOKEN` is returned when the vocabulary cannot continue the grammar.
- Evidence on synthetic dev cases (1056, phone-info, not the owner's held-out set):
  - P5 proof model (900 steps): constrained and unconstrained outputs are identical (0 differences; all 1056 parse either way).
  - Under-trained model (150 steps), unconstrained: malformed 100% (944 malformed JSON, 101 unknown tool, 11 unexpected field).
  - Under-trained model, constrained: malformed 0%, exact 0.062, coverage 0, wrong execution 0. The confidence gate rejects all of its outputs, as designed.
- Commands: `./gradlew :core:test :app:assembleDebug :app:lintDebug`; `python -m pytest training/tests -q`.
- Results: VERIFIED locally. 199 core tests, 0 failures. 30 Python tests pass. Debug APK builds. Lint 0 errors, 30 warnings (unchanged).
- NOT VERIFIED:
  - The 0% malformed rate on the owner's held-out set (that set does not exist yet).
  - Constrained-decoding latency on the phone. The PC benchmark model took 53–208 ms per generation.
  - Everything on the device.
- Next: the owner's training, held-out sets and adoption (training/README.md). Next engineering phase: P8, Qwen tool calling.
