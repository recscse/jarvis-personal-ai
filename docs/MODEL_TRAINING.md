# JARVIS model training guide

How the owner builds and specialises the models JARVIS uses, and how a trained model gets onto the phone and is judged. Decisions behind this guide: `docs/DECISIONS.md` D-002 (brain), D-003 (voice), D-004 (OTP data rules).

Status: **the training pipeline is owner-run and outside this repository**. The in-app tool-call schema and scoring harness are **Planned** (see §7). Until they exist, train against the data format below and evaluate manually.

## 1. What is trained, and what is reused

| Part | Model | Trained by owner? | Where | Effort |
|---|---|---|---|---|
| Wake word "Hey JARVIS" | openWakeWord-class detector (~1 MB) | Yes | Google Colab or laptop CPU | ~1 week |
| Brain | Pretrained SLM + LoRA adapter | Yes (fine-tune) | Free Colab/Kaggle GPU (T4 16 GB) for ≤4B with QLoRA | 3–6 weeks |
| Voice | Piper-class TTS fine-tuned on 1–2 h of consented recordings | Optional | Colab | 1–2 weeks (mostly recording) |
| Speech-to-text | Android on-device recogniser now; Whisper-small fine-tune later | Optional, later | Colab | later |
| Phone-control and phone-info specialists | microGPT-style ~1 M-parameter models trained from scratch on generated tool-call data | Yes | Laptop CPU or free Colab | Spec: `docs/SPECIALIST_MODELS_SPEC.md` §6–7 |
| Memory embeddings | Small pretrained embedding model | No | — | — |

Paid GPU rental is an owner decision; free tiers are sufficient for the first iterations.

## 2. Learning path (separate from the app)

1. Karpathy's microGPT, then nanoGPT: understand tokenisation, attention and training.
2. Unsloth (or Hugging Face TRL + PEFT) Colab notebooks: first LoRA fine-tune.
3. openWakeWord training notebook: first audio model.
4. The JARVIS brain fine-tune below.

From-scratch models are learning exercises; they are not loaded as the production brain (D-002).

## 3. Brain: base model selection

Candidates (pretrained, instruction-tuned, with official `.litertlm` builds to verify before use):

- **Gemma 3n E2B / E4B** — designed for phones; check the model licence/terms.
- **Qwen3 0.6B / 1.7B / 4B** — strong tool calling, optional thinking mode; Apache-2.0 for the published LiteRT builds checked so far.

Select by measurement on the target phone (time-to-first-token, generation speed, peak memory, battery, heat) **and** by tool-call accuracy on the held-out set. Record results in `docs/ANDROID_BUILD_AND_DEVICE_VALIDATION.md`.

## 4. Training data format

One JSON object per line (JSONL), chat format. The system message lists the tools **as generated from the app's capability manifests** (never hand-maintained copies once the export exists).

```json
{"messages":[
  {"role":"system","content":"<persona text>\nTools:\n<tool schemas>"},
  {"role":"user","content":"kal ki meeting kab hai?"},
  {"role":"assistant","content":"{\"tool\":\"read_calendar\",\"args\":{\"day\":\"tomorrow\"}}"}
]}
```

Cover, in English, Hindi and Hinglish:

- single tool calls with correct arguments,
- multi-step plans (tool → observation → next tool → final answer),
- clarifying questions when an argument is missing or ambiguous,
- refusals and "not possible" answers for unsupported requests,
- plain conversation and document questions (answer only from supplied evidence),
- the persona: calm, concise, polite, short spoken replies; never claims an action succeeded without a verified result.

Target size: 3,000–10,000 reviewed examples to start.

## 5. Data rules (mandatory)

- **Never** include real OTPs, passwords, tokens, contacts, phone numbers, addresses or message contents. Use clearly fake values.
- Drafts may be generated with a larger model only if no personal data is sent to it and the owner approves that service; every example is human-reviewed.
- Store datasets, recordings and checkpoints **outside this repository** (they are large and may be personal). Commit only schemas, scripts and small synthetic fixtures, if approved.
- Keep a held-out test set (300–500 examples) that is never used for training.

## 6. From trained model to phone

1. Fine-tune with QLoRA; save the adapter.
2. Merge the adapter into the base model.
3. Convert to `.litertlm` with Google's LiteRT/LiteRT-LM conversion tooling for that architecture; quantise for mobile.
4. Record the file's SHA-256, base model, adapter version and training-data version.
5. Copy to the phone (`adb push <file> /sdcard/Download/`), then in JARVIS choose **Choose .litertlm model**.
6. Run the benchmark protocol and the scoring set; compare with the previous model before switching.

## 7. Evaluation targets

| Metric | Target to adopt a model |
|---|---|
| Correct tool and arguments on held-out set | ≥ 95% |
| Invalid / unparseable tool JSON | ≤ 1% |
| Asks for clarification when required | ≥ 90% |
| Time to first token on target phone | ≤ 2 s for typical commands |
| Peak memory | fits comfortably in 8 GB alongside the OS |

Planned in-repo support: tool schema export from capability manifests, a scoring harness that runs a model over the test set and reports these metrics, and on-device benchmark capture.

## 8. Voice training notes

- Record in a quiet room with a decent microphone; read prepared sentences covering English (and Hindi if needed) in the target calm, formal style.
- Keep written consent/licence for the speaker (D-003); do not commit recordings.
- Export the voice model in a format the app supports once custom TTS is implemented (Planned).
