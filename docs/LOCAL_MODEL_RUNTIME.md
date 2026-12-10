# JARVIS local conversational model runtime

## Current implementation

JARVIS uses Google's LiteRT-LM Android Kotlin API as its first local text-generation runtime. The Android app does not download weights or call a cloud inference provider. The user selects a compatible `.litertlm` model file through Android's document picker; JARVIS copies it to app-private storage and remembers the selected path.

Text and push-to-talk voice enter the same `ConversationOrchestrator`. Each turn searches only the user's imported local documents, resolves the top four passage IDs through `PassageEvidenceLookupService`, and passes only hash-verified excerpts to the model. The prompt builder bounds each excerpt to 900 characters and labels retrieved content as untrusted reference data. The conversation coordinator tracks an estimated session budget and compacts before the next turn would exceed it: it resets the model conversation and replays the newest complete user/assistant turns that fit, followed by the current prompt. Replayed history is explicitly labelled untrusted conversational context, not verified evidence. Current-turn document evidence is retrieved and hash-verified again; old evidence excerpts are not carried forward as facts.

The model has no registered tools. It cannot call Android APIs, send messages, modify files, create reminders or trigger external side effects. Model output is not independently verified sentence-by-sentence by the evidence evaluator; the UI labels generated text accordingly and separately lists local context sources.

## Context budgeting and compaction

- Default policy budget: 4,096 estimated session tokens, with 512 tokens reserved for the next response and 256 for the system instruction.
- The selected LiteRT-LM model does not currently expose tokenizer/context metadata through this adapter. `Utf8ConversationTokenEstimator` therefore uses a deterministic UTF-8-byte heuristic; this is a guardrail estimate, not an exact tokenizer count or a measured model context limit.
- The budget and estimator are injectable in the platform-independent core so a model-specific tokenizer and verified context limit can replace the fallback when available.
- When a new prompt plus the reserved output/system budget would exceed the policy limit, JARVIS recreates the conversation and replays the newest complete turns that fit. It never silently truncates a user turn or splits a user/assistant pair.
- Replayed assistant text is marked untrusted and is not treated as verified evidence. Each new turn retrieves current local document evidence independently.
- **Clear conversation** resets both the LiteRT conversation and the coordinator's history/budget counters. Failed or empty generation invalidates tracked context and forces a clean model reset before the next turn.

## Runtime ownership

`LiteRtLocalConversationRuntime` owns `Engine` and `Conversation` on one dedicated single-thread executor. Model initialization is off the main thread. Streaming, cancellation, conversation reset and close operations are serialized on the same executor. The conversation closes before the engine. An engine whose initialization fails is not closed, following LiteRT-LM's lifecycle guidance.

The CPU backend is intentionally the initial compatibility baseline. Do not switch the default to GPU/NPU until the actual Vivo T3 5G backend support and performance are measured.

## Model file

The app accepts `.litertlm` files only, copies them into app-private `files/models`, rejects files over 3 GiB and computes a SHA-256 fingerprint for the private filename. It does not keep a persistent document-provider URI or download a model. The user must check the model card, supported runtime version, model license and exact file format before importing.

First small-model benchmark candidate: [Qwen3-0.6B on LiteRT Community](https://huggingface.co/litert-community/Qwen3-0.6B). The LiteRT-LM Android guidance lists this as a roughly 0.6 GB `.litertlm` model. This is a benchmark candidate, not a final selected model or a claim of verified performance on the Vivo T3 5G.

Official runtime guide: [LiteRT-LM for Android](https://developers.google.com/edge/litert-lm/android).

## Build toolchain

- Android Gradle Plugin: 8.13.0
- Gradle: 8.13 required by AGP 8.13
- Kotlin Gradle Plugin / Compose compiler plugin: 2.3.0
- KSP: 2.3.4
- LiteRT-LM Android: 0.18.0
- Android compile SDK: 35; min SDK: 26

## First-run procedure

1. Build and install the debug APK with `./gradlew :app:installDebug` (JDK 21, Android SDK platform 35).
2. Download a compatible `.litertlm` model from its official model card on a trusted workstation or device browser; review its license and model card.
3. Copy the model to the phone or keep it in a provider visible to Android's system file picker.
4. Open JARVIS, choose **Choose .litertlm model**, select the file and wait for initialization to finish.
5. Test a short text prompt, a follow-up question, **Clear conversation**, push-to-talk and offline TTS.
6. Verify the phone remains responsive and record first-load time, time-to-first-token, tokens/second, peak memory, battery and thermal state.

## Known gaps

- The actual LiteRT-LM AAR has not been compiled in this environment; the Android build is not yet verified.
- No model weights are included. A model file must be imported before chat is available.
- CPU is the only configured backend; GPU/NPU benchmark and selection remain open.
- Context compaction uses an estimated UTF-8 token budget until a model-specific tokenizer/context limit is available; real model token counts and context-window behaviour still need device validation.
- Model-generated text is not yet validated with the structured claim/evidence pipeline.
- Hindi, English and Hinglish answer quality and speech recognition need a human-reviewed test set.
- No action tools are registered. Phone automation remains out of scope until each capability has typed arguments, authorization, approval policy, durable execution journaling and independent verification.

## Runtime settings and performance logging

- All runtime settings (backend CPU/GPU, topK/topP/temperature, response character limit, persona/system instruction) are in `ModelRuntimeSettings` with validated defaults. Do not reintroduce inline values in `LiteRtLocalConversationRuntime`.
- The runtime logs `JarvisPerf` lines: `event=model_load` (load_ms, model_bytes, backend) and `event=generate` (ttft_ms, total_ms, prompt_chars, response_chars, chars_per_s, cancelled). Numbers only; prompts and responses are never logged.
