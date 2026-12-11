"""Tests for the training pipeline. Run from the repository root: python -m pytest training/tests -q"""
import json
import subprocess
import sys
from pathlib import Path

import pytest
import torch

from jarvis_micro import jmm
from jarvis_micro.common import (FIXTURES, MODELS, QWEN, Vocab, canonical, load_alphabet, load_schema, normalize,
                                 read_jsonl, validate, write_jsonl)
from jarvis_micro.model import GPT, GPTConfig

TRAINING = Path(__file__).resolve().parents[1]
SCHEMA = load_schema()


def fixture(name):
    return json.loads((FIXTURES / name).read_text(encoding="utf-8"))


# --- parity with the app (the Kotlin TrainingParityTest checks the same fixtures) ------------------------------------

def test_alphabet_fixture_is_well_formed():
    alphabet = load_alphabet()
    assert len(alphabet) == len(set(alphabet)) == 192
    assert alphabet[:4] == ["<bos>", "<sep>", "<eos>", "<unk>"]


def test_normalize_matches_app_fixture():
    for case in fixture("normalize-cases.json")["cases"]:
        assert normalize(case["input"]) == case["normalized"], case["input"]


def test_canonical_matches_app_fixture_and_validates():
    for entry in fixture("canonical-calls.json")["calls"]:
        assert canonical(entry["call"], SCHEMA) == entry["text"]
        call, rejection = validate(entry["text"], SCHEMA)
        assert rejection is None and canonical(call, SCHEMA) == entry["text"]


@pytest.mark.parametrize("text,code", [
    ("", "EMPTY"), ("{", "MALFORMED_JSON"), ("[]", "NOT_AN_OBJECT"), ('{"route":"gpt"}', "UNKNOWN_ROUTE"),
    ('{"tool":"fly","args":{}}', "UNKNOWN_TOOL"), ('{"tool":"torch","args":{}}', "MISSING_ARGUMENT"),
    ('{"tool":"torch","args":{"on":"maybe"}}', "INVALID_ARGUMENT_VALUE"), ('{"tool":"set_timer","args":{"seconds":0}}', "INVALID_ARGUMENT_VALUE"),
    ('{"tool":"set_alarm","args":{"time":"25:00"}}', "INVALID_ARGUMENT_VALUE"), ('{"tool":"torch","args":{"on":true,"x":1}}', "UNKNOWN_ARGUMENT"),
    ('{"tool":"get_battery","clarify":"x"}', "INVALID_CLARIFY"), ('{"tool":"get_battery","extra":1}', "UNEXPECTED_FIELD"),
])
def test_validate_rejects_like_the_parser(text, code):
    assert validate(text, SCHEMA) == (None, code)


# --- dataset generator ------------------------------------------------------------------------------------------------

def run_generator(model, seed, count, out):
    subprocess.run([sys.executable, str(TRAINING / "generate_dataset.py"), "--model", model, "--seed", str(seed),
                    "--count", str(count), "--out", str(out)], check=True, capture_output=True)


@pytest.mark.parametrize("model", sorted(MODELS))
def test_generator_is_deterministic_valid_and_split_cleanly(model, tmp_path):
    run_generator(model, 7, 3000, tmp_path / "a")
    run_generator(model, 7, 3000, tmp_path / "b")
    run_generator(model, 8, 3000, tmp_path / "c")
    for name in ("train.jsonl", "dev.jsonl", "manifest.json"):
        assert (tmp_path / "a" / name).read_bytes() == (tmp_path / "b" / name).read_bytes()
    assert (tmp_path / "a" / "train.jsonl").read_bytes() != (tmp_path / "c" / "train.jsonl").read_bytes()

    train, dev = read_jsonl(tmp_path / "a" / "train.jsonl"), read_jsonl(tmp_path / "a" / "dev.jsonl")
    vocab = Vocab(load_alphabet())
    domain = MODELS[model]
    for row in train + dev:
        call, rejection = validate(row["output"], SCHEMA)
        assert rejection is None, row
        assert canonical(call, SCHEMA) == row["output"], "outputs must be canonical"
        assert row["input"] == normalize(row["input"]), "inputs must already be normalised"
        assert not vocab.unknown_chars(row["input"] + row["output"])
        if "tool" in call and row["output"] != QWEN:
            assert SCHEMA["tools"][call["tool"]]["domain"] == domain
    assert not {r["input"] for r in train} & {r["input"] for r in dev}
    kinds = [r["kind"] for r in train]
    assert 0.15 < kinds.count("qwen") / len(kinds) < 0.3
    assert kinds.count("other_domain") > 0
    mine = {t for t, s in SCHEMA["tools"].items() if s["domain"] == domain}
    for lang in ("en", "hi", "hinglish"):
        assert {r["tool"] for r in train if r["lang"] == lang and r["tool"]} == mine, lang
    manifest = json.loads((tmp_path / "a" / "manifest.json").read_text(encoding="utf-8"))
    assert manifest["tools_hash"] == SCHEMA["tools_hash"]
    assert manifest["train_data_version"].startswith(f"{model}-s7-n3000-")


# --- model, .jmm export and training smoke test ----------------------------------------------------------------------

def test_model_parameter_names_are_the_jmm_layout():
    model = GPT(GPTConfig(vocab_size=192, n_layer=2))
    names = set(model.jmm_tensors())
    assert names <= set(jmm.slot_names(2)) and "lm_head.weight" not in names
    assert names == set(jmm.slot_names(2)) - {"lm_head.weight"}


def test_full_size_model_has_spec_parameter_count():
    assert 800_000 <= GPT(GPTConfig(vocab_size=192)).num_params() <= 950_000


def test_jmm_round_trip_f32_and_int8(tmp_path):
    config = GPTConfig(vocab_size=192, n_layer=1, n_head=2, n_embd=16, block_size=32)
    tensors = GPT(config).jmm_tensors()
    kwargs = dict(name="phone-info", version="t", tools_hash=SCHEMA["tools_hash"], config=config.to_dict(), vocab=load_alphabet())
    jmm.write(tmp_path / "m.jmm", tensors, **kwargs)
    header, loaded = jmm.read(tmp_path / "m.jmm")
    assert header["arch"]["vocab_size"] == 192 and header["tools_hash"] == SCHEMA["tools_hash"]
    for name, t in tensors.items():
        assert torch.equal(loaded[name], t), name
    jmm.write(tmp_path / "q.jmm", tensors, quantize=True, **kwargs)
    _, quantized = jmm.read(tmp_path / "q.jmm")
    for name, t in tensors.items():
        if t.dim() == 2:
            half_step = t.abs().amax(dim=1, keepdim=True) / 127 / 2 + 1e-7
            assert torch.all((quantized[name] - t).abs() <= half_step), name
        else:
            assert torch.equal(quantized[name], t)


def test_training_smoke_reduces_loss_and_exports(tmp_path):
    data = tmp_path / "data"
    run_generator("phone-info", 3, 400, data)
    out = tmp_path / "model"
    result = subprocess.run([sys.executable, str(TRAINING / "train_micro.py"), "--data", str(data), "--out", str(out),
                             "--layers", "1", "--heads", "2", "--embd", "32", "--batch", "32", "--max-steps", "60",
                             "--eval-every", "30", "--eval-limit", "5", "--lr", "3e-3", "--warmup", "5", "--device", "cpu"],
                            check=True, capture_output=True, text=True, encoding="utf-8")
    report = json.loads((out / "train_report.json").read_text(encoding="utf-8"))
    assert report["history"][-1]["loss"] < 0.8 * report["first_loss"], result.stdout
    subprocess.run([sys.executable, str(TRAINING / "export_jmm.py"), "--checkpoint", str(out / "checkpoint.pt"), "--version", "t"],
                   check=True, capture_output=True)
    header, _ = jmm.read(out / "phone-info.jmm")
    assert header["name"] == "phone-info" and header["train_data_version"].startswith("phone-info-s3-")
    golden = json.loads((out / "phone-info.golden.json").read_text(encoding="utf-8"))
    assert len(golden["cases"]) == 5 and all(len(c["tokens"]) == len(c["logits"]) for c in golden["cases"])
    assert (out / "phone-info-int8.jmm").stat().st_size < (out / "phone-info.jmm").stat().st_size


# --- evaluation -------------------------------------------------------------------------------------------------------

def test_evaluate_counts_fallback_wrong_execution_and_rules(tmp_path):
    battery, alarm6, alarm7 = ('{"tool":"get_battery","args":{}}', '{"tool":"set_alarm","args":{"time":"06:00"}}',
                               '{"tool":"set_alarm","args":{"time":"07:00"}}')
    clarify = '{"tool":"set_alarm","clarify":"time"}'
    cases = [{"id": "1", "input": "a", "lang": "en", "expected": battery},
             {"id": "2", "input": "b", "lang": "en", "expected": alarm6},
             {"id": "3", "input": "c", "lang": "hi", "expected": QWEN},
             {"id": "4", "input": "d", "lang": "hi", "expected": clarify}]

    def micro(id_, output, mean=0.99, parse="accepted"):
        return {"id": id_, "output": output, "parse": parse, "status": "COMPLETE", "mean_p": mean, "min_p": 0.9}

    write_jsonl(tmp_path / "cases.jsonl", cases)
    write_jsonl(tmp_path / "micro.jsonl", [micro("1", battery), micro("2", alarm7), micro("3", battery, mean=0.5),
                                           micro("4", "{oops", parse="MALFORMED_JSON")])
    write_jsonl(tmp_path / "rules.jsonl", [{"id": "1", "output": battery, "parse": "accepted"}, {"id": "2", "output": QWEN, "parse": "accepted"},
                                           {"id": "3", "output": QWEN, "parse": "accepted"}, {"id": "4", "output": clarify, "parse": "accepted"}])
    report_path = tmp_path / "report.json"
    subprocess.run([sys.executable, str(TRAINING / "evaluate.py"), "--cases", str(tmp_path / "cases.jsonl"), "--micro",
                    str(tmp_path / "micro.jsonl"), "--rules", str(tmp_path / "rules.jsonl"), "--report", str(report_path)],
                   check=True, capture_output=True)
    report = json.loads(report_path.read_text(encoding="utf-8"))
    o = report["overall"]
    assert o["exact_match"] == 0.25
    assert o["malformed_rate"] == 0.25
    assert o["not_mine_accuracy"] == 1.0  # low confidence falls back to Qwen
    assert o["wrong_execution_rate"] == 0.25  # alarm at 07:00 instead of 06:00
    assert o["clarify_accuracy"] == 0.0
    assert report["rules_overall"]["coverage"] == pytest.approx(2 / 3)
    assert report["per_lang"]["hi"]["cases"] == 2
    assert report["checks"]["beats_rules"] is False and report["adopt"] is False


def test_evaluate_model_scope_treats_other_domain_calls_as_qwen(tmp_path):
    open_app = '{"tool":"open_app","args":{"app":"youtube"}}'
    write_jsonl(tmp_path / "cases.jsonl", [{"id": "1", "input": "youtube kholo", "lang": "hinglish", "expected": QWEN}])
    write_jsonl(tmp_path / "rules.jsonl", [{"id": "1", "output": open_app, "parse": "accepted"}])
    report_path = tmp_path / "report.json"
    subprocess.run([sys.executable, str(TRAINING / "evaluate.py"), "--model", "phone-info", "--cases", str(tmp_path / "cases.jsonl"),
                    "--micro", str(tmp_path / "rules.jsonl"), "--rules", str(tmp_path / "rules.jsonl"), "--report", str(report_path)],
                   check=True, capture_output=True)
    report = json.loads(report_path.read_text(encoding="utf-8"))
    assert report["rules_overall"]["not_mine_accuracy"] == 1.0
    assert report["rules_overall"]["wrong_execution_rate"] == 0.0


# --- adoption (phase P6) ----------------------------------------------------------------------------------------------

def passing_report(sha, model="phone-info"):
    return {"model": model, "model_sha256": sha, "adopt": True, "checks": {"beats_rules": True},
            "cases_per_language": {"en": 120, "hi": 80, "hinglish": 120},
            "overall": {"cases": 320, "exact_match": 0.97, "malformed_rate": 0.0, "not_mine_accuracy": 0.99,
                        "wrong_execution_rate": 0.003, "clarify_accuracy": None, "coverage": 0.9, "precision": 0.99,
                        "counts": {"not_mine": 110}}}


def tiny_jmm(path):
    config = GPTConfig(vocab_size=192, n_layer=1, n_head=2, n_embd=16, block_size=32)
    jmm.write(path, GPT(config).jmm_tensors(), name="phone-info", version="t", tools_hash=SCHEMA["tools_hash"],
              config=config.to_dict(), vocab=load_alphabet(), quantize=True)
    import hashlib
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run_adopt(model, report, tmp_path):
    (tmp_path / "report.json").write_text(json.dumps(report), encoding="utf-8")
    return subprocess.run([sys.executable, str(TRAINING / "adopt.py"), "--model", str(model), "--report", str(tmp_path / "report.json")],
                          capture_output=True, text=True, encoding="utf-8")


def test_adopt_writes_record_and_keeps_weights(tmp_path):
    model = tmp_path / "phone-info-int8.jmm"
    sha = tiny_jmm(model)
    result = run_adopt(model, passing_report(sha), tmp_path)
    assert result.returncode == 0, result.stdout
    header, tensors = jmm.read(tmp_path / "phone-info-int8-adopted.jmm")
    _, original = jmm.read(model)
    assert all(torch.equal(tensors[k], original[k]) for k in original)
    record = header["adoption"]
    assert record["adopted"] is True and record["evaluated_sha256"] == sha and record["held_out_cases"] == 320
    assert record["not_mine_cases"] == 110 and "clarify_accuracy" not in record["metrics"]


@pytest.mark.parametrize("change,message", [
    (lambda r: r.update(adopt=False), "does not say ADOPT"),
    (lambda r: r.update(model="phone-control"), "--model phone-info"),
    (lambda r: r.update(model_sha256="0" * 64), "SHA-256 mismatch"),
    (lambda r: r["overall"].update(cases=299), "at least 300"),
    (lambda r: r["overall"]["counts"].update(not_mine=99), "not-mine"),
    (lambda r: r["cases_per_language"].pop("hi"), "'hi' cases"),
])
def test_adopt_refuses_weak_or_mismatched_evidence(tmp_path, change, message):
    model = tmp_path / "phone-info-int8.jmm"
    report = passing_report(tiny_jmm(model))
    change(report)
    result = run_adopt(model, report, tmp_path)
    assert result.returncode == 1 and message in result.stdout
    assert not (tmp_path / "phone-info-int8-adopted.jmm").exists()
