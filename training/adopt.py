"""Adopt an evaluated micro-model (docs/SPECIALIST_MODELS_SPEC.md §7.4, phase P6).

    python training/adopt.py --model training/out/models/phone-info/phone-info-int8.jmm --report training/out/eval/report.json

Writes <model>-adopted.jmm: the same weights with an "adoption" record in the header. The app lets a model route commands
only if that record exists and passes its own re-check, and only after the owner switches it on.

Refuses unless:
- the report says ADOPT;
- it was scored with --model for this specialist;
- it scored exactly this file (SHA-256 recorded by :core:microPredict);
- the held-out set is large enough: 300+ cases, 100+ not-mine, 30+ per language in en, hi and hinglish (spec §7.2).
"""
import argparse
import datetime
import hashlib
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from jarvis_micro import jmm  # noqa: E402

MIN_CASES, MIN_NOT_MINE, MIN_PER_LANGUAGE = 300, 100, 30  # mirrors AdoptionThresholds (MicroModelSettings.kt)
LANGUAGES = ("en", "hi", "hinglish")
METRICS = ("exact_match", "malformed_rate", "not_mine_accuracy", "wrong_execution_rate", "clarify_accuracy", "coverage", "precision")


def adoption_problems(header, report, sha256):
    overall = report.get("overall") or {}
    per_lang = report.get("cases_per_language") or {}
    problems = []
    if not report.get("adopt"):
        problems.append("the report does not say ADOPT")
    if report.get("model") != header["name"]:
        problems.append(f"the report was not scored with --model {header['name']}")
    if report.get("model_sha256") != sha256:
        problems.append("the report scored a different file (SHA-256 mismatch); run :core:microPredict on this exact file")
    if overall.get("cases", 0) < MIN_CASES:
        problems.append(f"held-out set has {overall.get('cases', 0)} cases; at least {MIN_CASES} are required")
    if (overall.get("counts") or {}).get("not_mine", 0) < MIN_NOT_MINE:
        problems.append(f"at least {MIN_NOT_MINE} not-mine cases are required")
    for lang in LANGUAGES:
        if per_lang.get(lang, 0) < MIN_PER_LANGUAGE:
            problems.append(f"at least {MIN_PER_LANGUAGE} '{lang}' cases are required (found {per_lang.get(lang, 0)})")
    return problems


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--model", required=True, help="the .jmm file that was evaluated")
    p.add_argument("--report", required=True, help="report.json written by evaluate.py --model ... --report")
    p.add_argument("--out", help="output path (default: <model>-adopted.jmm)")
    args = p.parse_args()

    model = Path(args.model)
    sha256 = hashlib.sha256(model.read_bytes()).hexdigest()
    header, _ = jmm.read(model)
    report = json.loads(Path(args.report).read_text(encoding="utf-8"))
    problems = adoption_problems(header, report, sha256)
    if problems:
        print("NOT ADOPTED:")
        for problem in problems:
            print(" -", problem)
        raise SystemExit(1)

    overall = report["overall"]
    record = {
        "adopted": True,
        "date": datetime.date.today().isoformat(),
        "evaluated_sha256": sha256,
        "held_out_cases": overall["cases"],
        "not_mine_cases": overall["counts"]["not_mine"],
        "cases_per_language": {k: v for k, v in report["cases_per_language"].items()},
        "metrics": {k: overall[k] for k in METRICS if overall.get(k) is not None},
        "beats_rules": bool(report["checks"]["beats_rules"]),
    }
    out = Path(args.out) if args.out else model.with_name(model.stem + "-adopted.jmm")
    jmm.rewrite_header(model, out, lambda h: {**{k: v for k, v in h.items() if k != "adoption"}, "adoption": record})
    print(f"ADOPTED: wrote {out}. Import it on the phone, then switch it on under Phone micro-models.")


if __name__ == "__main__":
    main()
