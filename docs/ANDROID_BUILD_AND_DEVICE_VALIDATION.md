# Android build and device validation gate

## Purpose

Turn the previously unverified Android integration into a repeatable gate. This is a build/verification milestone, not a claim that the app has already run successfully on a handset.

## Automated CI gate

`.github/workflows/android-ci.yml` runs for pull requests targeting `main` and pushes to `main`.

Environment:

- Ubuntu GitHub-hosted runner
- JDK 17
- Gradle 8.13
- Android SDK platform 35 and build-tools 35.0.0

Required commands:

```bash
gradle --no-daemon :core:test
gradle --no-daemon :app:assembleDebug
```

The Android build compiles the real declared Android dependencies, including LiteRT-LM and Room/KSP. It is not a substitute for migration tests against an Android SQLite runtime or physical-device inference. CI uploads the debug APK after a successful build and preserves test/build reports for diagnosis.

## Acceptance criteria

- [ ] `:core:test` passes under the repository's actual Gradle/JUnit configuration.
- [ ] `:app:assembleDebug` passes with the declared LiteRT-LM AAR and Room/KSP processor; no API stubs are used.
- [ ] Room schema output is generated and reviewed; migration tests cover every supported version transition.
- [ ] Debug APK installs and launches on the Vivo T3 5G.
- [ ] SAF import works for TXT, Markdown and text-based PDF; URI permission survives app restart.
- [ ] Local search, evidence inspection, text conversation, push-to-talk, streaming, cancellation, clear/reset and context compaction work on device.
- [ ] A compatible user-selected `.litertlm` model initializes and generates a response without network access.
- [ ] Record first-load time, time-to-first-token, generation speed, peak memory, battery and thermal behaviour for at least two candidate models/backends before selecting a default.

## Device test record

Record the handset's exact Android/Funtouch OS build, model file and SHA-256, runtime/library version, backend, test steps, raw measurements and observed failures. Do not infer GPU/NPU support from chipset specifications. Do not treat the 4,096-token heuristic as the model's actual context limit.

## Explicitly out of scope for this gate

- No model download or paid/cloud inference.
- No wake-word/background microphone service.
- No phone actions, messaging, calendar writes or autonomous tool execution.
- No claim that a passing CI build proves device performance or semantic answer quality.
