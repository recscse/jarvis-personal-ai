# Specialist micro-models, phone tools and routing — build specification

Status: **Specification (approved direction). P1 (tool contract), P2 (phone-info tools + rule router), P3 (phone-control tools, clarify flow, app-name resolver) P4 (micro-model runtime, `.jmm` loader/importer, golden test) P5 (training pipeline in `training/`) and the P6 adoption gate + micro-model routing stage implemented in source 2026-12-11; P2–P4 and P6 not yet device-verified; no model trained and adopted by the owner yet (the owner's part of P6); later phases not yet implemented.** Decision D-010 records the owner's direction. Nothing in this document is built until the engineering log says so.

Audience: the owner and any coding assistant implementing JARVIS. Read `AGENTS.md`, `docs/ARCHITECTURE.md` and `docs/DECISIONS.md` first. This spec extends the existing control layer (`CapabilityManifest`, `ActionExecutionPipeline`, `TaskOrchestrator`, `RoomExecutionJournal`); it does not replace it.

---

## 1. Purpose

JARVIS should run the phone and answer questions about the phone **quickly and reliably**, using small models the owner trains, while the pretrained Qwen model stays responsible for conversation, reasoning and anything the small models are not sure about.

| Component | Job | Trained by owner | Runs |
|---|---|---|---|
| **Router** | Decide where a turn goes: phone-control, phone-info, or Qwen | Rules first, then optionally a micro classifier | Kotlin, < 5 ms |
| **Phone-control micro-model** | Turn a command into a tool call (open app, alarm, timer, torch…) | Yes, from scratch (microGPT-style) | Pure Kotlin, < 50 ms |
| **Phone-info micro-model** | Turn a question about the phone into an info query (battery, time, storage…) | Yes, from scratch (microGPT-style) | Pure Kotlin, < 50 ms |
| **Qwen (brain)** | Conversation, documents, multi-step reasoning, fallback | Fine-tuned (D-002) | LiteRT-LM |
| **Control layer** | Validate, authorise, approve, execute, verify | No — deterministic code | Kotlin (built) |

### Goals

1. A spoken or typed phone command completes end-to-end (understand → authorise → execute → verify → reply) in **under 1 second** on the target phone when a micro-model handles it.
2. English, Hindi (Devanagari) and Hinglish phrasings work for every v1 tool.
3. One source of truth for tools: manifests in code generate the tool list for the micro-models, Qwen prompts, training data and evaluation.
4. Every model is replaceable: the rule-based baseline works before any model exists; a trained model is adopted only when it beats the baseline on the held-out set.

### Non-goals (v1)

- Micro-models do not hold conversations, answer general knowledge or read documents.
- No reading of SMS, notifications or OTPs (blocked by D-004).
- No Accessibility-service automation, no screen scraping, no broad storage scanning.
- No calls or messages sent without exact-action approval (consequential tier).
- No model downloads by the app; model files are imported by the owner like the `.litertlm` model.

---

## 2. Turn flow

```
 text / push-to-talk / wake word
            │
            ▼
   CentralTaskEntry.submit(text)            (one durable task per turn — existing)
            │
            ▼
   TurnRouter ───────────────────────────────────────────────┐
     1. RuleRouter        (exact, high-precision patterns)    │
     2. MicroRouter       (optional trained classifier)       │ "qwen" / unsure
     3. default → Qwen                                         │
            │ "control" / "info"                               ▼
            ▼                                        ConversationOrchestrator (Qwen)
   Specialist proposer                                  (later: Qwen tool calls, §8)
     PhoneControlModel / PhoneInfoModel                        │
     → ToolCall JSON                                           │
            │                                                  │
            ▼                                                  │
   ToolCallParser  (strict JSON + schema validation)           │
     invalid / low confidence ─────────────────────────────────┘
            │ valid
            ▼
   ActionProposal → ActionExecutionPipeline (existing)
     registry → argument validation → policy → approval gate
     → journal RUNNING → executor → journal result → verifier
            │
            ▼
   ReplyComposer (template from verified result; no model)
            │
            ▼
   screen + TTS  ("Battery is at 64 percent.")
```

Rules:

- Every model output (micro or Qwen) is an **untrusted proposal**. The control layer decides.
- A malformed, unknown or low-confidence proposal is **never executed**. It falls back to Qwen (for conversation) or to a clarifying question (for an action with a missing argument).
- The reply for a tool turn is produced by a deterministic template from the **verified** result, not by a model, so it cannot claim something that did not happen.
- If the verifier returns `INCONCLUSIVE`, the reply says what was requested, not that it succeeded ("I've asked Android to open WhatsApp").

---

## 3. Tool contract (extension of `CapabilityManifest`)

The existing manifest has argument names only. Add a typed schema, a model-facing description, examples and reply templates. All of this lives in trusted code.

```kotlin
// core/src/main/kotlin/com/jarvis/core/tools/ToolSpec.kt  (new)
enum class ArgType { STRING, INT, TIME_OF_DAY, DURATION_SECONDS, ENUM, BOOLEAN, APP_NAME }

data class ArgSpec(
    val name: String,
    val type: ArgType,
    val required: Boolean,
    val description: String,
    val enumValues: List<String> = emptyList(),
    val minInt: Int? = null,
    val maxInt: Int? = null,
    val maxLength: Int = 64
)

enum class ToolDomain { PHONE_CONTROL, PHONE_INFO, KNOWLEDGE, CONVERSATION }
enum class LockTier { HARMLESS, PERSONAL, SECRET, CONSEQUENTIAL }   // ARCHITECTURE §6

data class ToolSpec(
    val manifest: CapabilityManifest,        // existing: id, version, risk, side effect, approval
    val domain: ToolDomain,
    val modelName: String,                   // short name the models emit, e.g. "get_battery"
    val modelDescription: String,            // one line shown to models
    val args: List<ArgSpec>,
    val lockTier: LockTier,
    val requiredAndroidPermissions: Set<String>,
    val replyTemplates: Map<String, String>, // outcome key → template, e.g. "ok" → "Battery is at {percent} percent."
    val trainingExamples: List<String> = emptyList()  // a few canonical phrasings; bulk data is generated (§6)
)
```

Invariants (enforced by unit tests):

- `manifest.allowedArgumentNames == args.map { it.name }` and `requiredArgumentNames` matches `required`.
- `modelName` is unique, `[a-z_]{3,32}`, and stable across versions; a breaking argument change bumps `manifest.version`.
- `LockTier.CONSEQUENTIAL` ⇒ `manifest.requiresApproval == true`.
- `requiredAndroidPermissions` are checked before execution; a missing permission yields a clear reply, never a crash.

### 3.1 Tool schema export

`ToolSchemaExporter` (core) produces one deterministic JSON document, `jarvis-tools-v<N>.json`, from the registered `ToolSpec`s:

```json
{
  "schema_version": 1,
  "tools_hash": "sha256 of the canonical tool list",
  "tools": [
    {"name": "get_battery", "domain": "PHONE_INFO", "version": 1,
     "description": "Battery level and charging state.", "args": []},
    {"name": "set_alarm", "domain": "PHONE_CONTROL", "version": 1,
     "description": "Set an alarm on the phone's clock app.",
     "args": [{"name": "time", "type": "TIME_OF_DAY", "required": true},
              {"name": "label", "type": "STRING", "required": false, "max_length": 40}]}
  ]
}
```

- Exported by a Gradle task (`./gradlew :core:exportToolSchema`) to `build/`, and checked by a unit test against a committed golden copy so changes are deliberate.
- The data generator, training scripts, evaluation harness and Qwen system prompt all read this file. **No hand-maintained tool lists anywhere else.**
- Every trained model records the `tools_hash` it was trained on; the app refuses to use a micro-model whose `tools_hash` differs from the running app's (it falls back to rules).

### 3.2 Tool-call wire format (what the models emit)

One line of compact JSON, max 256 characters:

```json
{"tool":"set_alarm","args":{"time":"06:00","label":"gym"}}
{"tool":"get_battery","args":{}}
{"route":"qwen"}
{"tool":"set_alarm","clarify":"time"}
```

- `route: qwen` — the specialist recognises this is not its job.
- `clarify: <arg>` together with `tool` — the right tool, but a required argument is missing ("set an alarm" → JARVIS asks "For what time?"). `args` may be omitted when a tool takes none.
- Argument values are normalised strings: `TIME_OF_DAY` as `HH:mm` 24-hour, `DURATION_SECONDS` as an integer, `APP_NAME` as spoken (resolved by code, §4.1).
- `ToolCallParser` (core) rejects: invalid JSON, unknown keys, unknown tool, unknown/missing args, wrong types, out-of-range values, over-length strings. Rejection reasons are counted in logs, never the text.

---

## 4. v1 tool catalogue

Ship in two batches. Each tool must have executor, verifier, reply templates, permission handling and tests before it is registered.

### 4.1 Batch A — phone info (read-only, no approval)

| modelName | Args | Android source | Verification | Tier | Reply example |
|---|---|---|---|---|---|
| `get_time` | — | `ZonedDateTime.now()` | Value read is the result | Harmless | "It's 6:42 PM." |
| `get_date` | — | `LocalDate.now()` | same | Harmless | "Today is Friday, 11 December." |
| `get_battery` | — | `BatteryManager` (`BATTERY_PROPERTY_CAPACITY`, charging status) | Value in 0–100 | Harmless | "Battery is at 64 percent and charging." |
| `get_storage` | — | `StatFs(Environment.getDataDirectory())` | Free ≤ total | Harmless | "You have 41 GB free of 256 GB." |
| `get_network` | — | `ConnectivityManager` active network capabilities (Wi-Fi / mobile / none) | Value read | Harmless | "You're on Wi-Fi." |
| `get_next_alarm` | — | `AlarmManager.getNextAlarmClock()` | Value read | Harmless | "Your next alarm is at 6 AM tomorrow." |
| `get_today_events` | `day` ENUM {today, tomorrow} | `CalendarContract.Instances` (needs `READ_CALENDAR`, requested on first use) | Query succeeded | **Personal** (locked: count only) | "You have 2 events today. First: Standup at 10." |

Info tools never send data off the device, and reply text containing personal content (calendar titles) is not logged.

### 4.2 Batch B — phone control

| modelName | Args | Executor | Independent verification | Tier / approval |
|---|---|---|---|---|
| `open_app` | `app` APP_NAME | Resolve spoken name against launcher apps (`PackageManager.queryIntentActivities(MAIN/LAUNCHER)`, label match incl. transliteration table), then `startActivity(launchIntent)` | Launch intent resolved and accepted → `INCONCLUSIVE` ("requested"); there is no reliable foreground check without usage access, so do not claim more | Harmless; ambiguous match ⇒ clarify with top 3 |
| `set_alarm` | `time` TIME_OF_DAY, `label` STRING? | `AlarmClock.ACTION_SET_ALARM` with `EXTRA_SKIP_UI` | `AlarmManager.getNextAlarmClock()` trigger time matches within 1 min → `VERIFIED`, else `INCONCLUSIVE` | Harmless |
| `set_timer` | `seconds` DURATION_SECONDS (1–86 400) | `AlarmClock.ACTION_SET_TIMER` with `EXTRA_SKIP_UI` | No public read-back → `INCONCLUSIVE`; reply says "I've asked the clock to start a 5-minute timer" | Harmless |
| `torch` | `on` BOOLEAN | `CameraManager.setTorchMode` | `TorchCallback` reports requested state within 1 s → `VERIFIED` | Harmless |
| `open_settings` | `page` ENUM {wifi, bluetooth, display, sound, battery, apps} | `Settings.ACTION_*` intent | Intent accepted → `INCONCLUSIVE` | Harmless |

Deferred to a later batch (need approval UI and contact handling): `call_contact`, `send_message` (CONSEQUENTIAL, exact-action approval every time), volume/DND changes (need extra permissions), anything touching notifications or SMS (D-004).

### 4.3 Executor/verifier placement

- `core/tools/` — `ToolSpec`, registry, parser, exporter, reply composer, router interfaces (platform-independent, unit-tested).
- `app/.../tools/` — Android executors and verifiers, one file per tool family, each behind the existing `CapabilityExecutor` / `PostconditionVerifier` interfaces.
- `CentralTaskEntry` gains a routing step; the existing local-conversation capability becomes one registered tool among others.

---

## 5. Router

```kotlin
// core/.../routing/TurnRouter.kt
sealed interface RouteDecision {
    data class Specialist(val domain: ToolDomain, val source: String, val confidence: Double) : RouteDecision
    data class DirectToolCall(val call: ToolCall, val source: String, val confidence: Double) : RouteDecision
    data class Clarify(val tool: String, val missingArg: String) : RouteDecision
    data object Conversation : RouteDecision
}
fun interface TurnRouterStage { fun route(text: String): RouteDecision? }  // null = no opinion
```

Stages, in order (first non-null wins):

1. **RuleRouter (baseline, ships first).** High-precision patterns per tool in English/Hindi/Hinglish ("battery", "बैटरी", "kitni battery"; "open X", "X kholo", "X खोलो"; "alarm … <time>"). Produces a `DirectToolCall` when arguments are fully extracted, `Specialist` when the domain is clear but arguments are not, otherwise `null`. Patterns come from `ToolSpec` configuration, not scattered regexes.
2. **MicroRouter (optional, later).** A trained classifier → {control, info, qwen} with a probability. Used only if its held-out accuracy beats RuleRouter's coverage-at-precision (§7).
3. **Default:** `Conversation` (Qwen).

Then for `Specialist(domain)` the matching micro-model generates a tool call; if no micro-model is installed, RuleRouter's argument extraction is used; if that fails, `Conversation`.

*As implemented (P6):*
- There is no MicroRouter classifier yet.
- After RuleRouter returns nothing, `MicroRouter` asks each adopted, switched-on specialist in turn (phone-info, then phone-control).
- A proposal is used only if:
  - generation completed;
  - mean and minimum token probability pass `MicroModelSettings`;
  - `ToolCallParser` accepts it against the tools callable on the device;
  - the tool is in that specialist's domain.
- Inference never runs on the UI thread: `CentralTaskEntry.routesToTool` stays rules-only, and `routesToToolIncludingSpecialists` / `submit` run the stage on a background dispatcher, caching the last decision so preview + turn cost one inference.
- Adoption:
  - `training/adopt.py` writes an `adoption` header record only for a file whose exact SHA-256 was scored ADOPT on a held-out set of 300+ cases (100+ not-mine, 30+ per language).
  - The app re-checks the record against `AdoptionThresholds`, verifies the file's SHA-256 on every load, and requires the owner's per-model switch, which starts off after every import.

Confidence thresholds are configuration (`RoutingSettings`, D-005): `minSpecialistConfidence` (default 0.85), `minToolCallConfidence` (default 0.80), `maxInputChars` for micro-models (default 160 — longer inputs go to Qwen).

---

## 6. Micro-models: design

Both specialists use the same architecture and the same Kotlin runtime; they differ only in training data and weights.

### 6.1 Architecture (microGPT / nanoGPT style)

| Item | v1 choice | Reason |
|---|---|---|
| Type | Decoder-only transformer, causal, pre-LayerNorm, GELU MLP, learned positional embeddings | Simplest to train and to implement in Kotlin |
| Tokeniser | **Character-level** over a fixed alphabet: lowercase Latin, digits, punctuation, space, Devanagari block (U+0900–U+097F), JSON symbols, plus `<bos>`, `<sep>`, `<eos>`, `<unk>` (~200 symbols) | No tokenizer training; Devanagari works; JSON output exact |
| Size | 4 layers, 4 heads, d_model 128, context 256 chars ⇒ ≈ 0.85 M parameters | Trains in minutes; ~3.4 MB float32, ~0.9 MB int8 |
| Input format | `<bos>{normalised user text}<sep>` → model generates `{tool-call JSON}<eos>` | One model, one task |
| Decoding | Greedy, max 128 output chars, stop at `<eos>` | Deterministic |
| Confidence | Mean per-token probability of the generated sequence, and the minimum token probability; both must pass thresholds | Cheap, calibratable on held-out data |

Grow only if the held-out score demands it (try 6 layers / d 192 before anything larger). Record every size change in the engineering log.

### 6.2 Constrained decoding (phase 2 of the runtime)

After v1 works, constrain generation to valid output: at each step mask characters that cannot continue a valid tool call for the current tool list (a small prefix automaton built from the schema export). This makes malformed JSON impossible and lets the model spend its capacity on choosing the tool and arguments.

Implemented in P7 (`core/micro/ToolCallGrammar.kt`; `MicroGptRuntime.generate(grammar = …)`):

- **Language.** Exactly the canonical text `ToolCallJson.canonical` writes for the specialist's own domain, restricted to the tools that are callable right now:
  - `{"route":"qwen"}`;
  - one clarify per required argument;
  - an invocation with every required argument and any subset of the optional ones, in schema order.
- **Values.** Each value is typed:
  - free text: no quote, backslash or control character, no leading or trailing whitespace, at most `maxLength`;
  - enum values;
  - `HH:mm` from 00:00 to 23:59;
  - integers within bounds, with no leading zeros;
  - `true`/`false`.
- **No dead ends.** Every prefix the automaton allows can still be completed, so decoding never gets stuck midway.
- **Decoding.** At each step the runtime takes the most likely token the grammar allows; `<eos>` is allowed only after a complete call. If the vocabulary cannot continue the grammar, generation ends with `INVALID_TOKEN`.
- **Confidence.** Confidence is still the chosen token's probability under the model's full distribution. If the model wanted something the grammar forbids, its confidence is low and the turn falls back to the conversation model, so masking never makes a bad guess look confident.
- **Defaults.** On by default (`MicroModelSettings.constrainedDecoding`). `:core:microPredict -Pconstrained=false` decodes without it, for comparison.
- **Still checked afterwards.** The parser, the callable-tool check, the domain check and the action pipeline still check every output.

### 6.3 Weights file format (`.jmm` — JARVIS micro-model)

```
magic "JMM1" | header length (u32) | header JSON (UTF-8) | tensors (little-endian)
header: { "name": "phone-info", "version": "2026.12.1", "arch": {...}, "vocab": [...],
          "tools_hash": "...", "dtype": "f32" | "int8", "tensors": [{"name","shape","offset","scale?"}],
          "train_data_version": "...", "eval": {"tool_accuracy": 0.97, ...} }
```

- Exact rules (implemented in `core/.../micro/JmmFormat.kt`, P4):
  - Header length is a little-endian u32 (≤ 1 MiB); tensor `offset` / `scale_offset` are byte offsets into the data section that follows the header.
  - `arch`: `{"type":"gpt","n_layer","n_head","n_embd","block_size","vocab_size","gelu":"erf"|"tanh","ln_eps"}`; `gelu` defaults to `erf` (PyTorch `nn.GELU()`), `ln_eps` to 1e-5.
  - Tensor names follow nanoGPT without the `transformer.` prefix: `wte.weight`, `wpe.weight`, `h.{i}.ln_1|ln_2.weight|bias`, `h.{i}.attn.c_attn|c_proj.weight|bias`, `h.{i}.mlp.c_fc|c_proj.weight|bias`, `ln_f.weight|bias`, optional `lm_head.weight` (absent = tied to `wte`). Matrices use PyTorch `nn.Linear` layout `[out, in]`. Every `.bias` is optional (absent = zero). Unknown, duplicate or missing required tensors refuse the file.
  - Per-tensor `dtype`: `f32`, or `int8` for matrices only — one signed byte per value plus one float32 scale per row at `scale_offset`, `w = q × scale[row]`.
  - `vocab`: one entry per token, each a single code point or one of `<bos>`, `<sep>`, `<eos>`, `<unk>` (required) and `<pad>`; no duplicates; length must equal `vocab_size`. The v1 alphabet is `MicroAlphabet.V1` (192 symbols).
  - NaN/infinite values, out-of-range offsets, wrong shapes and a `tools_hash` different from the app's refuse the file.
- The app imports `.jmm` files through the document picker into app-private storage (same pattern as `LocalModelFileStore`), records SHA-256 and refuses files whose `tools_hash` does not match the app.
- No `.jmm` file is committed to this repository; small test fixtures with random weights may be generated in tests.

### 6.4 Kotlin runtime

- `core/.../micro/MicroGptRuntime.kt`: pure Kotlin forward pass (embedding, attention with KV cache, MLP, LayerNorm, softmax), `FloatArray` maths, no dependencies, so it is unit-tested on the JVM.
- **Golden test:** the training export script writes a tiny model plus input/expected-logits fixture; the Kotlin test must match PyTorch logits to 1e-4. This proves the runtime is correct before any real model is trusted.
  - Implemented in P4 with an independent PyTorch reference (`core/src/test/resources/micro/golden_reference.py`, test tooling, not training code): weights come from an integer hash re-implemented in Kotlin, so no weights are committed; only expected logits (`golden_logits.json`). The P5 export must additionally emit its own fixture for each trained model.
- Runs on a background dispatcher; one inference at a time; cancellable between tokens.
- Performance targets on the target phone: load < 100 ms, generate a 40-character tool call < 50 ms (int8). Logged as numbers only (`JarvisPerf event=micro_generate model=phone-info chars=… ms=…`).

---

## 7. Training

Training code lives outside the app module, in `training/` (decision D-011): scripts, synthetic templates and tiny test fixtures only — never datasets, recordings, weights or personal data. See `training/README.md` for the step-by-step workflow.

### 7.1 Data generation

`generate_dataset.py` reads `jarvis-tools-v<N>.json` and per-tool template files. *As implemented (P5): templates are JSON, not YAML (no extra dependency) — `training/templates/tools/<tool>.json` with `variants` (fixed `args`, `slots` naming a generator per argument, or `clarify`), plus `slots.json`, `negatives.json` and `noise.json`. The YAML below shows the intent:*

```yaml
# templates/get_battery.yaml
tool: get_battery
phrasings:
  en: ["what's my battery", "battery level", "how much charge is left", "is my phone charging"]
  hi: ["बैटरी कितनी है", "फोन चार्ज हो रहा है क्या"]
  hinglish: ["battery kitni hai", "kitna charge bacha hai", "phone charge ho raha hai kya"]
noise: [prefix_politeness, filler_words, asr_typos, missing_punctuation]
```

```yaml
# templates/set_alarm.yaml
tool: set_alarm
slots:
  time: {generator: time_of_day, spoken_forms: ["6 am", "6:30 in the morning", "subah 6 baje", "सुबह 6 बजे", "half past six"]}
  label: {generator: short_label, optional: true}
phrasings:
  en: ["set an alarm for {time}", "wake me up at {time}", "alarm at {time} for {label}"]
  hinglish: ["{time} ka alarm laga do", "mujhe {time} uthana"]
clarify_phrasings:        # → {"clarify":"time"}
  en: ["set an alarm", "i need an alarm"]
```

Every generated example is `{"input": "...", "output": "<tool-call JSON>"}`. The generator also produces:

- **Negatives → `{"route":"qwen"}`**: general questions, chit-chat, document questions, requests for unsupported actions ("book a cab", "send money"). Aim for ~30% of the dataset so the model learns to say "not mine".
- **Cross-domain negatives**: info phrasings labelled `qwen` in the control model's data and vice versa (or `route` to the other specialist, if the router needs it).
- **ASR-style noise**: lowercase, no punctuation, common recogniser misspellings, Hinglish spelling variants (kholo/kolo, alarm/alaram).
- Spoken numbers and times normalised in the output only (`"subah 6 baje"` → `"06:00"`).

Volume: 20 000–100 000 synthetic examples per model. Generation is deterministic from a seed and recorded as `train_data_version`.

### 7.2 Held-out evaluation set (most important file)

- **Hand-written by the owner**, not generated: 300+ real phrasings per model, the way you actually speak, in all three languages, including messy and ambiguous ones, plus 100+ "not mine" inputs.
- Never used for training or template writing after creation. Stored outside the repo (it reflects personal speech).
- The generator must not be tuned by looking at failures in this set; collect new failures into a separate "dev" set and keep the held-out set blind.

### 7.3 Training script

`train_micro.py` (PyTorch, single file, nanoGPT-style):

- Loss only on output tokens (after `<sep>`).
- AdamW, lr 3e-4 → cosine decay, batch 256, dropout 0.1, 5–20 epochs; early stop on dev exact-match.
- Runs on a laptop CPU in under an hour for 1 M parameters; free Colab GPU in minutes.
- Exports `.jmm` (f32 and int8 per-row quantised), the golden-logits fixture, and an eval report JSON.

### 7.4 Metrics and adoption thresholds

| Metric (held-out) | Adopt when |
|---|---|
| Exact tool + args match | ≥ 95% |
| Malformed or schema-invalid output | ≤ 0.5% (0% after constrained decoding) |
| Correct `route: qwen` on not-mine inputs | ≥ 97% |
| Wrong tool executed at the chosen confidence threshold | ≤ 0.5% |
| Correct `clarify` when an argument is missing | ≥ 90% |
| Beats RuleRouter coverage at equal or better precision | Required |

The evaluation harness (`evaluate.py`, mirrored by a Kotlin JVM test for the runtime) reports these per language. A model that misses any threshold is not switched on; RuleRouter remains.

### 7.5 Relationship with Qwen fine-tuning

The same schema export and generator produce Qwen tool-calling data later (`docs/MODEL_TRAINING.md` §4). Qwen handles multi-step requests and the long tail; micro-models handle the frequent, simple commands fast. Both share the wire format in §3.2, so `ToolCallParser` treats them identically.

---

## 8. Qwen tool calling (after Batch A/B work with rules and micro-models)

- System prompt tool list generated from the schema export (never hand-written).
- Qwen output parsed by the same `ToolCallParser`; at most N tool calls per turn (`maxToolCallsPerTurn`, default 3) and a step/time budget from configuration.
- Measure base Qwen3 (0.6B and 1.7B) on the same held-out set before fine-tuning.

---

## 9. Privacy, security and safety rules (mandatory)

1. Models propose; the control layer decides. No model can register tools, change permissions, skip approval or lower risk.
2. Training data is synthetic or written by the owner. No real contacts, numbers, messages, OTPs, locations or calendar entries.
3. Micro-models never receive phone data as input except the user's own command text. Phone data is read by executors at run time and goes only into the reply.
4. Logs: counts, durations, tool names, outcome codes. Never user text, transcripts, replies, calendar content or app lists.
5. Lock tiers (ARCHITECTURE §6) are applied by the control layer using `ToolSpec.lockTier`; e.g. `get_today_events` while locked replies with a count only.
6. Model files (`.jmm`, `.litertlm`) are imported by the owner, hash-recorded, never downloaded by the app, never committed.
7. Unknown outcome (`SideEffectState.UNKNOWN`) is never replayed automatically (existing invariant).

---

## 10. Configuration (D-005)

`RoutingSettings`, `MicroModelSettings` (paths, thresholds, max input/output chars, enabled flags per specialist), `ToolSettings` (enabled tools, per-tool reply style). Defaults validated with `require` like `VoiceSettings` / `WakeWordSettings`. The owner can disable any tool or model without a code change.

---

## 11. Delivery phases and acceptance criteria

Each phase is one focused branch and PR, with tests, engineering-log entry and CI.

| Phase | Deliverable | Acceptance |
|---|---|---|
| **P1 Tool contract** | `ToolSpec`, `ArgSpec`, registry, `ToolCallParser`, `ToolSchemaExporter` + golden file, `ReplyComposer` | Parser rejects every malformed case in a table-driven test; export is deterministic; manifest/spec consistency tests pass |
| **P2 Phone-info tools + RuleRouter** | Batch A executors/verifiers; RuleRouter; routing inside `CentralTaskEntry`; UI shows tool turns | "battery kitni hai" / "what time is it" / "बैटरी कितनी है" answered by voice end-to-end through the journal in < 1 s on device; non-matching input still reaches Qwen; locked-tier behaviour tested |
| **P3 Phone-control tools** | Batch B executors/verifiers; clarify flow; app-name resolver | Alarm set and verified via next-alarm read-back; torch state verified; ambiguous app name asks with options; `INCONCLUSIVE` replies worded honestly |
| **P4 Micro runtime** | `MicroGptRuntime`, `.jmm` loader/importer, golden-logits test, perf logging | Kotlin logits match PyTorch fixture ≤ 1e-4; tools-hash mismatch refused; load/generate within targets on device |
| **P5 Training pipeline** | Generator, templates, `train_micro.py`, `evaluate.py`, export (location per D-011) | Reproducible dataset from seed; eval report with §7.4 metrics per language |
| **P6 Train + adopt specialists** | Phone-info then phone-control models trained by owner and imported | Meets §7.4 thresholds on the owner's blind held-out set; switch on per specialist; RuleRouter stays as fallback |
| **P7 Constrained decoding** | Prefix automaton from schema (`ToolCallGrammar`, §6.2) | 0% malformed output on held-out set (engineering done; owner held-out run pending) |
| **P8 Qwen tool calling** | Qwen prompt from export; same parser; budgets | Base Qwen measured; fine-tune only after the scoring harness exists |

Do not start P6 before P2–P5 are merged: the models need real tools, a parser and a score to beat.

---

## 12. Open questions for the owner

- **D-011 (decided 2026-12-11):** training scripts and synthetic templates live in this repo under `training/`; datasets, held-out sets and weights stay outside.
- Batch C priorities after v1: calls/messages with approval, volume/DND, media control, or reminders?
- Should the phone-info and phone-control specialists be one model with two output domains instead of two models? Default in this spec: two models, because they can be trained, evaluated and switched on independently; revisit after P6 measurements.
