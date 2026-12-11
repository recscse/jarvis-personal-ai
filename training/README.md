# Training JARVIS phone micro-models

Step-by-step workflow for training the two small specialist models: **phone-info** for questions about the phone, and **phone-control** for commands. Read `docs/SPECIALIST_MODELS_SPEC.md` §6–§7 for the design.

This folder holds code, synthetic templates and tiny test fixtures only (decision D-011). Generated data, checkpoints, `.jmm` files and reports go to `training/out/`, which git ignores. Your hand-written held-out set always stays outside the repository.

## 0. Setup (once)

```bash
python -m pip install -r training/requirements.txt   # Python 3.10+, CPU PyTorch is enough
python -m pytest training/tests -q                    # about 3 minutes on a laptop CPU
```

## 1. Write your held-out set first (most important file)

- Write at least 300 phrasings per model, the way you actually speak, in English, Hindi and Hinglish. Include messy and ambiguous ones, plus at least 100 that are *not* phone commands.
- Store it **outside** the repository, for example `D:/jarvis-private/heldout-phone-info.jsonl`.
- Never train on it, and never edit templates while looking at its failures. Collect new failures in a separate dev file instead (spec §7.2).

One JSON object per line (see `examples/cases-example.jsonl` for the format; it is only an example, not a held-out set):

```json
{"id":"h1","input":"battery kitni bachi hai","lang":"hinglish","expected":"{\"tool\":\"get_battery\",\"args\":{}}"}
{"id":"h2","input":"who won the match yesterday","lang":"en","expected":"{\"route\":\"qwen\"}"}
```

`expected` is the canonical tool call (spec §3.2):
- Times are `HH:mm` (24-hour).
- Timer lengths are seconds (a number).
- Torch takes `true` or `false`.
- App names are written as you say them.

## 2. Generate the synthetic dataset

```bash
python training/generate_dataset.py --model phone-info --seed 1 --count 30000 --out training/out/data/phone-info
```

- The output is deterministic: the same seed, templates and tool list always give identical files. `manifest.json` records the `train_data_version`.
- To teach new phrasings, edit `templates/tools/<tool>.json`, `templates/negatives.json`, `templates/slots.json` or `templates/noise.json`.
- **Known limitation:** the templates never generate a bare hour like "6 baje" without am/pm or subah/shaam. The correct answer depends on the current time, so the rule router handles those inputs instead.

## 3. Train

```bash
python training/train_micro.py --data training/out/data/phone-info --out training/out/models/phone-info
```

- The defaults follow the spec: 4 layers, 4 heads, d_model 128, context 256 (≈ 0.85 M parameters), batch 256, learning rate 3e-4, early stop on dev exact-match.
- On a CPU, use `--threads 4` (the default): more threads were much slower on the development machine.
- A full run takes roughly an hour on a laptop CPU, or a few minutes on a free Colab GPU (`--device cuda`).

## 4. Export and verify against the app's runtime

```bash
python training/export_jmm.py --checkpoint training/out/models/phone-info/checkpoint.pt --version 2026.12.1
./gradlew :core:verifyMicroModel -Pmodel=training/out/models/phone-info/phone-info.jmm -Pfixture=training/out/models/phone-info/phone-info.golden.json
```

The verify step must print `OK`: the Kotlin runtime has to reproduce the PyTorch logits to 1e-4.

## 5. Evaluate on your held-out set

The app's own Kotlin code makes the predictions, so the score is what the phone will actually do:

```bash
./gradlew :core:microPredict -Pmode=micro -Pcases=D:/jarvis-private/heldout-phone-info.jsonl -Ppredictions=training/out/eval/micro.jsonl -Pmodel=training/out/models/phone-info/phone-info-int8.jmm
./gradlew :core:microPredict -Pmode=rules -Pcases=D:/jarvis-private/heldout-phone-info.jsonl -Ppredictions=training/out/eval/rules.jsonl
python training/evaluate.py --model phone-info --cases D:/jarvis-private/heldout-phone-info.jsonl --micro training/out/eval/micro.jsonl --rules training/out/eval/rules.jsonl --report training/out/eval/report.json
```

The report scores each language separately against the adoption thresholds of spec §7.4:

| Metric | Must be |
|---|---|
| Exact tool + argument match | ≥ 95% |
| Malformed output | ≤ 0.5% |
| Not-mine inputs correctly left to Qwen | ≥ 97% |
| Wrong action executed | ≤ 0.5% |
| Correct clarify question | ≥ 90% |
| Beats the rule router | Higher coverage, precision at least equal |

Only a model that prints `ADOPT` may be adopted. Until then the rule router stays in charge.

## 6. Adopt

```bash
python training/adopt.py --model training/out/models/phone-info/phone-info-int8.jmm --report training/out/eval/report.json
```

This writes `phone-info-int8-adopted.jmm`: the same weights, with an adoption record in the header. It refuses unless all of these hold:
- the report says ADOPT;
- it was scored with `--model phone-info`;
- it scored this exact file (SHA-256);
- the held-out set had 300+ cases, 100+ not-mine cases and 30+ cases in each of en, hi and hinglish.

`:core:microPredict` prints the app's own verdict ("App adoption check …") for any `.jmm`. It decodes with the same tool-call grammar as the phone (spec §6.2); add `-Pconstrained=false` to see what the model writes without it.

## 7. Import and switch on

1. Copy the `-adopted.jmm` file to the phone and use **Import .jmm micro-model** in JARVIS.
2. The app checks the tool list (`tools_hash`), records the SHA-256, re-checks the adoption record against its own thresholds and shows load and generation times.
3. A new import always starts switched off. Tap **Use phone-info for commands**.

From then on:
- Rules still answer first.
- The model is tried only for phrasings the rules miss, and its proposal is used only when it is confident and the parser accepts it.
- A file that changes after import, or stops matching the tool list, is switched off automatically.
- `adb logcat -s JarvisPerf:I` shows `event=micro_route` lines with timings and outcome codes only.
