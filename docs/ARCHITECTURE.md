# JARVIS target architecture

This is the durable design for the complete assistant. It describes **where the system is going**; the code, tests and `docs/ENGINEERING_LOG.md` describe **what exists and is verified today**. Every component below is marked **Built**, **Partial** or **Planned**. Do not describe a Planned component as working.

Related documents: `AGENTS.md` (rules), `docs/DECISIONS.md` (decided and pending choices), `docs/MODEL_TRAINING.md` (models the owner trains), `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md` (device testing and benchmarks), `docs/LOCAL_MODEL_RUNTIME.md` (current inference runtime).

## 1. Goal

A personal voice assistant that runs primarily on the owner's phone, understands English, Hindi and Hinglish, answers from the owner's own data, performs approved tasks on the phone and paired laptop, and never acts without deterministic policy, approval where required, and independent verification.

Realistic scope: a fast, reliable assistant for daily tasks and personal knowledge, with simple multi-step plans. Not a general superintelligence. Hard reasoning may be routed to a larger model on the paired laptop.

## 2. System overview

```
 Activation          Hearing            Brain (untrusted)          Control (trusted)             Hands
 ──────────          ───────            ─────────────────          ─────────────────             ─────
 Push-to-talk ─┐                       ┌───────────────────┐      ┌──────────────────────┐     ┌──────────────────┐
 Wake word ────┼──► Speech-to-text ──► │ Small language    │ ───► │ Task orchestrator    │ ──► │ Capabilities      │
 Assistant key ┘    (on device)        │ model (SLM)       │ tool │ Policy + approvals   │     │ (Android / laptop)│
                                       │ intent, plan,     │ call │ Execution journal    │ ◄── │ results           │
                    Retrieval ◄──────► │ tool-call JSON    │ JSON │ Postcondition verify │     └──────────────────┘
                    Memory    ◄──────► └───────────────────┘      └──────────┬───────────┘
                                                                              ▼
                                        Speech (TTS, streamed) ◄── Verified outcome text ──► Screen
```

The model only **proposes**. The deterministic control layer decides, executes and verifies. This boundary is non-negotiable (see `AGENTS.md`).

## 3. Components

| # | Component | Responsibility | Status |
|---|---|---|---|
| 1 | Activation | Push-to-talk button | **Built** |
| | | Default-assistant entry (power-button long press, lock screen) | Planned |
| | | Wake word ("Hey JARVIS") in a microphone foreground service | **Partial** — opt-in, on-device speech-recogniser loop; device-verified NOT yet; low-power engine pending D-009 |
| 2 | Speech-to-text | Android on-device `SpeechRecognizer`, no network fallback | **Built** (device locale only) |
| | | Optional Whisper-class model for Hinglish | Planned |
| 3 | Brain (SLM) | LiteRT-LM runtime loading an owner-selected `.litertlm` model | **Built** (CPU; device-verified load pending) |
| | | Turn router (rules first, optional trained classifier) and owner-trained phone-control / phone-info micro-models in pure Kotlin | Planned — `docs/SPECIALIST_MODELS_SPEC.md` (D-010) |
| | | Structured intent + tool-call JSON with strict schema validation | Planned (priority 2) |
| | | Optional larger model on the paired laptop for hard reasoning | Planned |
| 4 | Control layer | `TaskOrchestrator`, `ActionExecutionPipeline`, approval gate, execution journal, verification | **Built** |
| | | `CentralTaskEntry` routing text and voice through one task | **Built** |
| 5 | Capabilities (hands) | Local conversation | **Built** |
| | | Document search and evidence | **Built** (not yet exposed as a model tool) |
| | | Open app, calendar read/create, alarms/reminders, call/message with confirmation | Planned |
| | | OTP reader (in-memory only) | Planned — **blocked on owner decision D-004** |
| 6 | Knowledge | SAF document import, PDF/TXT/MD extraction, FTS4 search, hash-verified evidence | **Built** |
| 7 | Memory | Scoped preferences and episodic memory with inspection and deletion | Planned |
| 8 | Voice output | Android offline TTS, offline-voice filtering | **Built** |
| | | Custom original voice (Piper/Kokoro-class), streamed, interruptible | Planned |
| 9 | Laptop companion | QR pairing, mutual authentication, encrypted channel, versioned capability protocol, revocation | Planned |
| 10 | Evaluation | Tool-call scoring harness over a held-out test set; device benchmarks | Planned |

## 4. The reasoning loop

Reasoning is a bounded loop owned by the orchestrator, not free-running model output:

1. **Understand**: the SLM classifies the turn (conversation, knowledge question, action) and extracts arguments. If required arguments are missing or ambiguous, it asks a clarifying question instead of guessing.
2. **Plan**: for actions, the SLM proposes a short plan of tool calls. `PlanValidator` checks structure and dependencies.
3. **Authorize**: each step is checked against the registered capability manifest (allowed arguments, risk level, side effects). External or high-impact steps require exact-action approval from the owner.
4. **Act**: the capability executes. The journal records RUNNING before dispatch and the outcome after.
5. **Observe and verify**: an independent postcondition check confirms the effect (for example the app is in the foreground, the event exists). Unknown outcomes are reconciled, never blindly replayed.
6. **Respond**: the reply is generated from verified results only and spoken in short form, with details on screen.

Limits per task (steps, time, tokens) are configuration, not constants in code.

## 5. Capabilities: contract for every tool

Every capability, phone or laptop, must define:

- a stable ID and version,
- a typed argument schema (the same schema the SLM is trained and prompted with),
- risk level and side-effect class (read-only, local write, external),
- the approval rule,
- an executor,
- an independent postcondition verifier,
- what is logged (never secrets, OTPs or raw personal content).

The tool list given to the model is generated from the registered manifests. It is never duplicated by hand in prompts or training scripts.

## 6. Lock-screen and sensitivity tiers

| Tier | Examples | Locked phone, speaker | Locked phone, paired earbuds | Unlocked / paired laptop |
|---|---|---|---|---|
| Harmless | time, set alarm, read today's calendar titles | Allowed | Allowed | Allowed |
| Personal | read messages, calendar details, document answers | Announce only | Allowed | Allowed |
| Secret | OTPs, codes | **Owner decision D-004** | **D-004** | **D-004** |
| Consequential | send message, call, create or delete data | Confirmation required | Confirmation required | Confirmation required |

The phone cannot reliably verify the speaker's identity by voice. Tier rules must not depend on voice matching.

## 7. Laptop companion

- Pairing by QR code shown on the phone; long-term keys stored in Android Keystore / OS keychain.
- Mutually authenticated, encrypted channel; every request carries the paired device ID and is journaled without secret content.
- Versioned capability protocol so phone and laptop can be updated independently.
- Revocation from the phone at any time.
- The laptop may host a larger model for hard reasoning; the phone remains the task owner.

## 8. Configuration, not hardcoding

- Model choice, backend, sampling, persona/system instruction, limits, retrieval sizes, budgets and tool availability are configuration with validated defaults.
- Current runtime settings live in `ModelRuntimeSettings` (app) and constructor parameters with defaults (core). Remaining fixed values (for example the 4 retrieved passages, 25 MiB import limit, 3 GiB model limit) must migrate to configuration when the code around them is next changed.
- No credentials, model URLs, device IDs or personal data in source.
- Persona text belongs in configuration, so the owner can change JARVIS's style without code changes.

## 9. Privacy and data rules

- Local-first. No cloud inference, downloads by the app, or external calls without explicit owner approval.
- OTPs, credentials and tokens are never persisted, logged or used for training. Any OTP feature keeps only the latest code in memory with a short expiry.
- Performance logs contain numbers only, never prompts or responses (`JarvisPerf` log tag).
- Training data is synthetic or owner-reviewed and privacy-filtered; it is stored outside this repository unless explicitly approved.
