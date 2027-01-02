# JARVIS decision record

Durable product and engineering decisions. Coding assistants must follow **Decided** entries and must not implement anything that depends on a **Pending** entry until the owner decides it. To change a decision, add a new entry that supersedes the old one; do not rewrite history.

Format: ID, date, status, decision, reason, consequences.

---

## D-001 — Build toolchain uses JDK 21 (2026-12-10) — Decided

- **Decision:** Core and app compile with a JDK 21 toolchain; Android CI uses JDK 21. The repository Gradle wrapper (8.14.3) is the only supported way to build.
- **Reason:** JDK 21 is the installed and supported JDK on the owner's machine; JDK 17 is not installed.
- **Consequences:** Build with `./gradlew`; do not pin a separate Gradle in CI.

## D-002 — The brain is a pretrained small language model, specialised by fine-tuning (2026-12-10) — Decided

- **Decision:** The on-device brain is a pretrained, instruction-tuned SLM of roughly 1–4B parameters, run through LiteRT-LM. Candidates: Gemma 3n (E2B/E4B), Qwen3 (0.6B/1.7B/4B). The owner specialises it with LoRA/QLoRA fine-tuning for tool calling, persona and English/Hindi/Hinglish.
- **Reason:** Models trained from scratch at personal scale (microGPT, nanoGPT, nanochat) are far weaker than pretrained models of the same size. They remain learning projects, not the production brain.
- **Consequences:** The app must load any compatible `.litertlm` file the owner selects; no model is bundled or hardcoded. A default is chosen only from measured device benchmarks (see `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`).

## D-003 — Voice identity is original or properly licensed (2026-12-10) — Decided

- **Decision:** JARVIS's voice is either trained from recordings of a consenting speaker (the owner, a consenting friend, or a licensed voice artist), an openly licensed voice/dataset with its terms met, or a blend of licensed voices. A calm, British-butler *style* is allowed.
- **Reason:** Cloning a real person's voice (including film actors) without permission is impersonation.
- **Consequences:** Record speaker consent/licence alongside any voice model. Never commit voice recordings or consent documents to this repository.

## D-004 — OTP access and lock-screen behaviour (2026-12-10) — **Pending owner decision**

- **Question:** May JARVIS read incoming SMS or notifications to find OTPs, and how may it reveal them?
- **Options proposed:**
  - A. When locked: announce only ("an OTP from HDFC arrived"); reveal the code only when unlocked.
  - B. Speak the code only through paired Bluetooth earbuds.
  - C. Send the code to the paired laptop over the authenticated channel.
  - D. Speak the code aloud while locked (not recommended: anyone nearby can obtain it).
- **Recommendation:** A + B + C. In every option the code is held in memory only, expires within minutes, and is never persisted, logged or used for training.
- **Blocked until decided:** SMS/notification reading, OTP capability, laptop OTP relay.

## D-005 — Configuration over hardcoding (2026-12-10) — Decided

- **Decision:** Model, backend, sampling, persona, limits, retrieval sizes and tool availability are configuration with validated defaults. The tool list shown to the model is generated from capability manifests.
- **Consequences:** New code must not embed these values inline. Existing fixed values migrate when their code is next changed (see `docs/ARCHITECTURE.md` §8).

## D-006 — Wake word after reliable foreground voice (2026-12-10) — Decided

- **Decision:** Push-to-talk remains the activation mode until foreground voice is verified on the target phone. A wake word is then added through a visible microphone foreground service; the default-assistant entry (power-button long press) may come earlier.
- **Reason:** Background microphone use costs battery and needs Android's visible-service rules; Vivo battery management must be measured.

## D-008 — Owner prioritises always-on "Hey JARVIS" listening (2026-12-10) — Decided, supersedes the timing in D-006

- **Decision:** The owner wants JARVIS to listen continuously and respond whenever addressed, without tapping. Hands-free conversation mode (one tap, then back-and-forth until "stop"/"bye"/silence) is the first step; a wake word in a visible microphone foreground service is the next voice milestone, ahead of the earlier "after foreground voice is reliable" timing.
- **Constraints kept:** visible foreground-service notification while listening; wake-word detection on-device only; no audio stored; battery impact measured on the target phone before enabling by default; lock-screen tiers in `docs/ARCHITECTURE.md` §6 still apply.

## D-007 — Name "JARVIS" is for personal use (2026-12-10) — Decided

- **Decision:** "JARVIS" is acceptable for this personal project. Choose a distinct name before any public app-store release.

## D-009 — Low-power wake-word engine (2026-12-11) — **Pending owner decision**

- **Context:** The first wake word (2026-12-11) loops the on-device Android speech recogniser. It needs no new files, but continuous full speech recognition costs more battery than a dedicated keyword-spotting model.
- **Question:** May JARVIS bundle or import a small on-device wake-word model, and which one?
- **Options proposed:**
  - A. Keep the speech-recogniser loop; measure battery first and decide afterwards.
  - B. openWakeWord-style model (Apache-2.0 code; check each model file's licence) trained on a synthetic "Hey JARVIS" phrase, imported by the owner like the `.litertlm` model.
  - C. A commercial engine (for example Porcupine): needs an account/access key and accepts its terms; not local-first in licensing.
- **Recommendation:** A now, then B if measured drain is too high. Any model stays on-device; no audio is stored.
- **Blocked until decided:** adding any wake-word model file or new wake-word dependency.

## D-010 — Owner-trained specialist micro-models for phone control and phone information (2026-12-11) — Decided

- **Decision:** In addition to the fine-tuned Qwen brain (D-002), JARVIS gets small models the owner trains from scratch (microGPT/nanoGPT style, ~1 M parameters, pure Kotlin inference): one turns phone commands into tool calls, one turns questions about the phone into info queries. A rule-based router ships first; Qwen remains responsible for conversation, documents, reasoning and fallback.
- **Reason:** Narrow tasks with a fixed tool list suit tiny models; they answer in milliseconds instead of seconds and are a practical way for the owner to build and own models.
- **Consequences:** Build per `docs/SPECIALIST_MODELS_SPEC.md`. Micro-model output is an untrusted proposal like any model output; models are adopted only when they beat the rule baseline on an owner-written held-out set. Model files are imported, hash-recorded and never committed.

## D-011 — Location of training code (2026-12-11) — **Pending owner decision**

- **Question:** May micro-model training scripts and synthetic data templates live in this repository under `training/`?
- **Recommendation:** Yes for scripts, templates and tiny synthetic fixtures; never datasets, held-out sets, recordings or weights.
- **Blocked until decided:** committing any training script or template to this repository (spec phase P5).

## D-012 — On-device neural voice (2026-12-30) — Decided 2026-12-31: yes (owner, via chat); dependency and voice model still need a licence check (D-003) before adding

- **Context:** the owner finds the Android system voice robotic. This change already helps without new dependencies: quality-first voice choice, neutral pitch/rate, sentence-by-sentence streaming speech, a voice picker. A genuinely natural voice needs a neural on-device text-to-speech engine.
- **Question:** may JARVIS add an on-device neural TTS engine (candidate: Piper voices run through sherpa-onnx) and import a licensed voice model file chosen by the owner?
- **Recommendation:** yes, as an optional engine behind the existing `OnDeviceVoiceController` interface. The voice model is imported by the owner like the language model (not bundled or downloaded by the app) and must be original or properly licensed (D-003). Keep Android TTS as the fallback.
- **Blocked until decided:** adding the dependency or any voice model; cloud TTS is not an option (local-first).
- **Update 2027-01-02:** see D-015 — Kokoro-82M through sherpa-onnx was chosen over Piper, and is bundled rather than imported.

## D-013 — Owner's stated OTP and message behaviour (2026-12-30) — Owner answered 2026-12-31 (see below); messages, OTP and notifications implemented by D-016 (2027-01-02); laptop relay and message sending not started

- **Owner request (chat, 2026-12-30):** ask "what is the OTP?" while working on a laptop and have JARVIS tell it, including while the phone is locked; check messages on request; read calendar, contacts; place and answer calls; search and play music.
- **Why this is not built yet:** it spans D-004 option D (speak aloud while locked, "not recommended") and option C (relay to a paired laptop). It also needs notification/SMS access, contact and call permissions, and an exact-action approval screen for calls and messages (`docs/SPECIALIST_MODELS_SPEC.md` §4.2). New tools also need a v2 tool catalog because the v1 tools hash is bound to the trained micro-models.
- **Recommendation:** keep D-004 A+B+C (announce-only when locked, speak through paired earbuds, relay to the paired laptop); OTPs are shown or spoken on explicit request only, never persisted or logged. Calls and messages always show an exact-action approval first.
- **Platform limit to tell the owner:** Android has no public API for closing another app; JARVIS can open apps, but not force-close them.
- **Blocked until decided:** SMS/notification reading, OTP relay, calls, contacts, messaging, music control.

### Owner answers, 2026-12-31 (chat)

- Locked-phone OTP/message behaviour: the owner chose to **speak aloud even when the phone is locked** (D-004 option D, which the repo recommended against). Recorded as the owner's decision; implementation must still never persist or log codes, must speak only on an explicit request, and should keep a setting to switch to announce-only. Laptop relay (option C) remains wanted.
- Neural voice (D-012): yes.
- Calls and messages: confirmed **by the owner's voice** (spoken "yes") after JARVIS reads back the exact action. Open question for the implementation: a spoken yes can be said by anyone nearby or by the assistant's own audio, so it needs echo protection and an on-screen fallback.

## D-014 — Bundled offline speech recognition: TinyASR (2026-01-02 session) — Approved by owner in chat ("34 MB it can be inbuilt")

- **Decision:** bundle Telegram's TinyASR (dkaraush/tinyasr, pinned to commit `8fe38eb`, Apache-2.0 since 2026-12-29 — verify `LICENSE` at the pinned commit; earlier releases were GPL-3.0) as the primary speech recogniser. English (`en.tzf`), Hindi/Marathi/Urdu (`hi-mr-ur.tzf`) and Silero VAD (MIT) are fetched from Telegram's Hugging Face repo by `scripts/build-tinyasr.sh` at build time and packed into the APK (about 70 MB). No download happens at run time; nothing is committed to git.
- **Why:** offline, streaming (live words, end-of-turn detection), much better Hindi than the device recogniser according to the project's own published benchmark (NOT VERIFIED on the owner's voice/phone).
- **Fallback:** if the native library or models are missing from a build, JARVIS uses Android's on-device recogniser exactly as before.
- **Limits:** one language per turn (chosen in Settings); about 120 MiB RAM while loaded; Hindi is written in Devanagari; Hinglish (English words inside Hindi) not yet validated. Language auto-detection (tinylid) is a later step.
- **Supply chain:** engine built from source in CI at a pinned commit; model file SHA-256 values are printed in the build log and stored as `assets/asr/SHA256SUMS.txt`. Pinning the expected hashes is a follow-up once the first build records them.

## D-015 — Bundled neural voice: Kokoro-82M (int8) through sherpa-onnx (2027-01-02 session) — Approved by owner in chat ("Do these here… step by step")

- **Decision:** bundle the `kokoro-int8-multi-lang-v1_0` model (Hindi and English; about 155 MB unpacked) and the sherpa-onnx 1.12.40 Android runtime. `scripts/fetch-kokoro.sh` downloads both in CI and checks pinned SHA-256 values (runtime AAR `a7699d6a…`, model archive `986f8279…`); nothing is committed to git. Files are unpacked once into app-private storage on first use.
- **Voice:** default is `bm_george` (calm British male); seven English voices can be chosen in Settings. Devanagari sentences automatically use the Hindi voice of the same gender (`hm_omega` id 33, `hf_alpha` id 31). Speaker ids were read from the model's own metadata. No real person's voice is imitated (D-003).
- **Why 1.12.40 and not the newest sherpa-onnx:** from v2.0.0 the runtime no longer contains espeak-ng, which Hindi text needs for pronunciation (the Kotlin API marks `dataDir` and `lang` as ignored from v2). Moving to v2 needs an external Hindi phonemizer (a separate task).
- **Licences (D-003 check):** Kokoro weights Apache-2.0; sherpa-onnx Apache-2.0; **espeak-ng is GPL-3.0-or-later and is compiled into the sherpa-onnx library.** Distributing an APK that contains it means the app as a whole should be released under a GPL-3.0-compatible licence with source available. The repository has no LICENSE file yet, and the owner intends to open-source JARVIS, so this is recorded as an open item: **choose the project licence (GPL-3.0 or AGPL-3.0 fit; MIT or Apache-2.0 alone do not cover the combined app).** Notices ship in `assets/tts/kokoro/licenses/`.
- **Fallback:** if the runtime or model is missing or fails to load, Android's text-to-speech is used exactly as before. While the neural voice loads on first launch the system voice covers.
- **Size:** the APK grows by about 150 MB (total roughly 260 MB). Play Store delivery would need an asset pack; not relevant to sideloading.
- **Not verified:** quality, speed and memory on the Vivo T3 5G; that sherpa-onnx honours the per-sentence language switch for Hindi; Hinglish written in Roman letters is spoken with the English voice.

## D-016 — Messages, one-time codes and notifications (2027-01-02 session) — Approved by owner in chat ("build it … read the messages, chats, OTP")

- **Tools (catalogue v2, read-only, no approval):** `read_messages` (unread SMS from the last 3 days, optionally from one sender), `get_otp` (newest code in SMS or notifications from the last 10 minutes), `read_notifications` (last 30 notifications seen by the listener). v1 is unchanged, so imported micro-models keep their `tools_hash`; only rule routing and execution use v2.
- **Permissions:** `READ_SMS` is requested on first use (runtime permission). Notification reading needs the owner to switch on notification access in Android settings; without it JARVIS says so. No INTERNET permission was added; the notification list is memory only (30 items, cleared when the listener stops).
- **Privacy rules kept:** message text and codes are never logged, stored in the journal or sent anywhere; codes are spoken digit by digit; long messages are trimmed and links are not read aloud.
- **Locked phone (owner's choice in D-013):** messages and notifications are never read while locked (the reply says to unlock). A requested one-time code IS spoken while locked, because the owner chose that; Settings has a switch to keep codes behind the lock. Default is on, as chosen. The repository's recommendation (announce only) still stands and the switch is the way to follow it.
- **Limits, stated plainly:** senders are read as the number or sender ID, not the contact name (contacts permission not requested yet). Android 15+ hides codes from notification listeners, so codes are found through the SMS inbox. Sideloaded installs may need "Allow restricted settings" in App info before Android lets JARVIS have notification access. JARVIS does not open over the lock screen, so hands-free reading while locked depends on wake-word handling and is NOT VERIFIED.
- **Not included:** sending messages or replying, WhatsApp-style chat history (only notifications), calls and contacts, laptop relay.

