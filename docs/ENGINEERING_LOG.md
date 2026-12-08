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
