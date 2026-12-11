# Android build and device validation gate

## Purpose

Turn the previously unverified Android integration into a repeatable gate. This is a build/verification milestone, not a claim that the app has already run successfully on a handset.

## Automated CI gate

`.github/workflows/android-ci.yml` runs for pull requests targeting `main` and pushes to `main`.

Environment:

- Ubuntu GitHub-hosted runner
- JDK 21
- Gradle 8.14.3 via the repository wrapper
- Android SDK platform 35 and build-tools 35.0.0
- KVM-accelerated API 35 emulator for Room migration instrumentation tests

Required commands:

```bash
./gradlew --no-daemon :core:test
./gradlew --no-daemon :app:assembleDebug
./gradlew --no-daemon :app:connectedDebugAndroidTest   # on the CI emulator
```

The Android build compiles the real declared Android dependencies, including LiteRT-LM and Room/KSP. It is not a substitute for migration tests against an Android SQLite runtime or physical-device inference. CI uploads the debug APK after a successful build and preserves test/build reports for diagnosis.

## Acceptance criteria

- [x] `:core:test` passes under the repository's actual Gradle/JUnit configuration (local and CI, 2026-12-10).
- [x] `:app:assembleDebug` passes with the declared LiteRT-LM AAR and Room/KSP processor; no API stubs are used.
- [x] Room schema output is generated (schemas 2 and 3 committed); migration tests run on the CI emulator.
- [x] Debug APK installs and launches on the target phone (2026-12-10).
- [ ] SAF import works for TXT, Markdown and text-based PDF; URI permission survives app restart.
- [ ] Local search, evidence inspection, text conversation, push-to-talk, streaming, cancellation, clear/reset and context compaction work on device.
- [ ] A compatible user-selected `.litertlm` model initializes and generates a response without network access.
- [ ] Record first-load time, time-to-first-token, generation speed, peak memory, battery and thermal behaviour for at least two candidate models/backends before selecting a default.

## Wake-word device checklist (feature added 2026-12-11, not yet device-verified)

Capture with `adb logcat -s JarvisWake:I JarvisVoice:I` (counts and codes only; transcripts are never logged).

- [ ] Turning "Listen for Hey JARVIS" on asks for microphone and notification permission; a persistent "Listening for Hey JARVIS" notification appears with a Stop action.
- [ ] With the app open and idle: "Hey JARVIS" starts hands-free conversation; "Hey JARVIS, <question>" answers the question aloud. Wake listening shows "Paused" while JARVIS listens/speaks and resumes about 1 s after it finishes.
- [ ] Push-to-talk while wake listening is active starts without a "recogniser busy" error.
- [ ] App in background, phone unlocked: without overlay access a "tap to talk" notification appears; with "display over other apps" granted the app opens and answers.
- [ ] Phone locked: only the notification appears; the conversation screen never opens over the lock screen.
- [ ] False wakes: 10 minutes of normal speech/TV without the name; count wakes. Saying the name mid-sentence must not wake.
- [ ] Wake phrases in English, Hindi ("सुनो जार्विस") and Hinglish ("suno jarvis"), quiet and noisy rooms; record hit rate out of 10 each.
- [ ] Notification Stop turns the setting off; revoking microphone permission stops the service with a visible reason.
- [ ] Screen off for 30 minutes: does Vivo battery management keep the service alive? Record battery % per hour with wake listening on vs off.
- [ ] Note whether the recogniser plays a start sound on every session.

## Phone-information tools checklist (spec phase P2, added 2026-12-11, not yet device-verified)

Works without a model loaded. Type or say each phrase; the reply must carry the label "Phone information · read from Android and verified" and be spoken for voice turns.

- [ ] "what's the time" / "abhi kitne baje hain" / "समय क्या हुआ है" → matches the status bar clock (12/24-hour setting respected).
- [ ] "what's today's date" / "aaj kaun sa din hai" → correct weekday and date.
- [ ] "battery kitni hai" / "बैटरी कितनी है" → matches the status bar; plug in a charger and the reply adds "and charging".
- [ ] "how much storage do I have left" → close to Settings › Storage.
- [ ] "am I connected to the internet" with Wi-Fi, mobile data and aeroplane mode → "Wi-Fi" / "mobile data" / "not connected".
- [ ] "when is my next alarm" with and without an alarm set in the Clock app.
- [ ] "what's on my calendar today" first time → permission prompt; deny → clear message; allow and ask again → count and first event; one event uses the singular reply; "kal ka schedule kya hai" uses tomorrow.
- [ ] With the phone locked (e.g. via the wake word later): calendar reply gives only the count.
- [ ] "how does a battery work" and "what time is it in London" still go to the conversation model.
- [ ] Reply latency from tap to text under 1 second.

## Phone-control tools checklist (spec phase P3, added 2026-12-11, not yet device-verified)

Works without a model loaded. Record what the Vivo clock/camera/settings apps actually do.

- [ ] "set an alarm for 6 am" / "kal subah 6 baje ka alarm laga do" / "सुबह 5 बजे का अलार्म लगा दो" → alarm appears in the Clock app; reply "Alarm set for …" when it is the next alarm, otherwise "I've asked the clock app…". Does the Vivo clock honour `EXTRA_SKIP_UI` or open its own screen?
- [ ] "alarm lagao" → "For what time?" → "6 baje" sets it; "rehne do" cancels; an unrelated question in between cancels.
- [ ] "set a timer for 5 minutes" / "5 minute ka timer laga do" / "aadha ghanta ka timer" → timer runs; reply says "I've asked the clock app…" (no read-back exists).
- [ ] "turn on the torch" / "torch jalao" / "flashlight band karo" → torch changes; reply "Torch is on/off" (read back). With the camera open → "in use by the camera".
- [ ] "open WhatsApp" / "youtube kholo" / "व्हाट्सएप खोलो" → app opens; reply "Opening …" labelled as not independently confirmed.
- [ ] "open you" with YouTube and YouTube Music installed → "Which one: YouTube or YouTube Music?" → "YouTube Music" opens it.
- [ ] "open door" → "I couldn't find an app called door." and nothing launches.
- [ ] "open wifi settings" / "bluetooth settings kholo" → correct settings page.
- [ ] After a launched app or settings page takes the screen, JARVIS stops listening (activity stops) and nothing is replayed when you return.

## Micro-model runtime checklist (spec phase P4, added 2026-12-11, not yet device-verified)

Make test files on the PC with `./gradlew :core:writeBenchmarkMicroModel` (random weights at the full v1 size, written to `core/build/micro/`; do not commit them) and copy them to the phone. Capture `adb logcat -s JarvisPerf:I`.

- [ ] Import `phone-info-benchmark-int8.jmm` via "Import .jmm micro-model" → status shows load and test-generation milliseconds; logcat has `event=micro_load` and `event=micro_generate` lines with numbers only. Spec targets: load < 100 ms, 40-character generation < 50 ms (int8). Record the numbers.
- [ ] Repeat with `phone-info-benchmark-f32.jmm` and record the numbers.
- [ ] Import any other file (for example a `.litertlm` or a renamed text file) → clear refusal, nothing installed.
- [ ] After the app's tool list changes (any future catalogue change), an old `.jmm` is refused with the tools_hash message.
- [ ] Phone commands still answer exactly as before the import (micro-models are not used for routing yet).

## Micro-model adoption and routing checklist (spec phase P6, added 2026-12-11, not yet device-verified)

Needs an owner-trained, adopted model (`training/README.md` steps 1–7). Capture `adb logcat -s JarvisPerf:I`.

- [ ] Importing a non-adopted `.jmm` (for example the benchmark file) shows "Not used for commands: not adopted …" and its switch is disabled.
- [ ] Importing the `-adopted.jmm` shows "Adopted: switch it on below"; it starts switched off; the switch turns it on.
- [ ] With it on: phrasings the rules already handle ("battery kitni hai") answer exactly as before, and logcat shows no `micro_route` line for them.
- [ ] A phrasing only the model knows (from your held-out set) is answered by the tool; logcat shows `event=micro_route … outcome=tool ms=…`. Record the ms.
- [ ] General questions still reach the conversation model; logcat shows `outcome=not_mine` or `low_confidence`.
- [ ] The UI never freezes while a model runs; type quickly and tap repeatedly during a turn.
- [ ] Without a conversation model loaded, a model-only phrasing still works; anything else asks you to load a model.
- [ ] "Hey JARVIS, <model-only phrasing>" works by voice.
- [ ] Re-importing any file switches the model off again.

## Device test record

Record the handset's exact Android/Funtouch OS build, model file and SHA-256, runtime/library version, backend, test steps, raw measurements and observed failures. Do not infer GPU/NPU support from chipset specifications. Do not treat the 4,096-token heuristic as the model's actual context limit.

## Benchmark protocol

Run for every candidate model and backend. Never change more than one variable between runs.

1. Install the current debug build: `./gradlew :app:installDebug` (or `adb install -r app/build/outputs/apk/debug/app-debug.apk`).
2. Copy the model: `adb push <model>.litertlm /sdcard/Download/`; record its SHA-256.
3. Charge above 50%, close other apps, let the phone cool to room temperature.
4. Start log capture: `adb logcat -c && adb logcat -s JarvisPerf:I` (numbers only; no prompts or responses are logged).
5. In JARVIS choose the model; record `event=model_load load_ms`.
6. Ask the fixed prompt set (below) three times each; record `ttft_ms`, `total_ms`, `chars_per_s` from `event=generate` lines.
7. Record peak memory: `adb shell dumpsys meminfo com.jarvis.app` (TOTAL PSS) during generation.
8. Record battery drop and temperature over 10 minutes of repeated prompts (`adb shell dumpsys battery`).

Fixed prompt set (no personal data): "Hello, who are you?"; "Explain in two sentences what a CPU does."; "Give me three tips to sleep better."; a question about an imported sample document; a Hindi prompt "मुझे आज के लिए तीन काम सुझाओ"; a Hinglish prompt "kal ke liye ek short plan banao".

`chars_per_s` counts characters, not tokens; compare models with the same prompts only.

## Device results

| Date | Phone / OS | Model (SHA-256 prefix) | Backend | Load | TTFT (median) | Chars/s (median) | Peak PSS | Notes |
|---|---|---|---|---|---|---|---|---|
| 2026-12-10 | vivo V2334 (MT6886) / Android 16 | Qwen3-0.6B (c5f39b41) | CPU | 2.3 s warm (first import 35–73 s incl. cache build and a duplicate-load bug, fixed) | 7.8 s | 18.2 with `/no_think`; 3.3 with thinking | ~1.8 GB during generation | Single prompt "Explain in two sentences what a CPU does." Thinking mode was 5.5× slower; `/no_think` now default. GPU not yet measured. Battery 100%, 29.6 °C. |

## Explicitly out of scope for this gate

- No model download or paid/cloud inference.
- No claim that the wake-word service works on the phone until the wake-word checklist above is recorded.
- No phone actions, messaging, calendar writes or autonomous tool execution.
- No claim that a passing CI build proves device performance or semantic answer quality.
