"""Score micro-model predictions against a held-out set with the adoption metrics of spec §7.4, per language.

Predictions come from the app's own code, so they score exactly what the phone would do:

    ./gradlew :core:microPredict -Pmode=micro -Pcases=heldout.jsonl -Ppredictions=micro.jsonl -Pmodel=phone-info-int8.jmm
    ./gradlew :core:microPredict -Pmode=rules -Pcases=heldout.jsonl -Ppredictions=rules.jsonl
    python training/evaluate.py --cases heldout.jsonl --micro micro.jsonl --rules rules.jsonl --report report.json

Held-out lines: {"id": "...", "input": "...", "lang": "en|hi|hinglish", "expected": "<canonical tool call>"}.
The held-out set is written by the owner, kept outside the repository and never used for training (spec §7.2).
A micro-model answer counts as "used" only when the parser accepted it, generation completed and both confidence
values pass the thresholds; anything else falls back to the conversation model (Qwen), like the app will do.
"""
import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from jarvis_micro.common import MODELS, QWEN, canonical, load_schema, read_jsonl, validate  # noqa: E402

THRESHOLDS = {  # spec §7.4
    "exact_match": (">=", 0.95),
    "malformed_rate": ("<=", 0.005),
    "not_mine_accuracy": (">=", 0.97),
    "wrong_execution_rate": ("<=", 0.005),
    "clarify_accuracy": (">=", 0.90),
}


DOMAIN = None  # set from --model: tool calls outside this specialist's domain count as "left to Qwen"


def canon(text, schema):
    call, _ = validate(text, schema)
    if call is None:
        return None
    if DOMAIN and "tool" in call and schema["tools"][call["tool"]]["domain"] != DOMAIN:
        return QWEN
    return canonical(call, schema)


def effective(pred, schema, min_mean, min_token):
    """What the app would do with this prediction: a canonical call, or QWEN when not used."""
    if pred is None or pred.get("parse") != "accepted":
        return QWEN
    if "status" in pred and (pred["status"] != "COMPLETE" or pred["mean_p"] < min_mean or pred["min_p"] < min_token):
        return QWEN
    return canon(pred["output"], schema) or QWEN


def metrics(cases, preds, schema, min_mean, min_token):
    n = len(cases)
    if n == 0:
        return None
    exact = malformed = wrong_exec = 0
    not_mine = not_mine_ok = clarify = clarify_ok = 0
    in_domain = covered = emitted = emitted_ok = 0
    for case in cases:
        expected = canon(case["expected"], schema)
        if expected is None:
            raise SystemExit(f"case {case['id']}: expected is not a valid tool call")
        pred = preds.get(str(case["id"]))
        raw = canon(pred["output"], schema) if pred and pred.get("parse") == "accepted" else None
        if pred is None or pred.get("parse") != "accepted":
            malformed += 1
        if raw == expected:
            exact += 1
        used = effective(pred, schema, min_mean, min_token)
        if expected == QWEN:
            not_mine += 1
            not_mine_ok += used == QWEN
        else:
            in_domain += 1
            covered += used == expected
        if '"clarify"' in expected:
            clarify += 1
            clarify_ok += used == expected
        if used != QWEN:
            emitted += 1
            emitted_ok += used == expected
            if '"args"' in used and used != expected:
                wrong_exec += 1
    return {
        "cases": n,
        "exact_match": exact / n,
        "malformed_rate": malformed / n,
        "not_mine_accuracy": not_mine_ok / not_mine if not_mine else None,
        "wrong_execution_rate": wrong_exec / n,
        "clarify_accuracy": clarify_ok / clarify if clarify else None,
        "coverage": covered / in_domain if in_domain else None,
        "precision": emitted_ok / emitted if emitted else None,
        "counts": {"not_mine": not_mine, "clarify": clarify, "in_domain": in_domain, "emitted": emitted},
    }


def passes(value, rule):
    op, limit = rule
    return value is None or (value >= limit if op == ">=" else value <= limit)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--cases", required=True)
    p.add_argument("--micro", required=True, help="predictions from :core:microPredict -Pmode=micro")
    p.add_argument("--rules", help="predictions from :core:microPredict -Pmode=rules (baseline to beat)")
    p.add_argument("--min-mean", type=float, default=0.80, help="MicroModelSettings.minMeanProbability")
    p.add_argument("--min-token", type=float, default=0.30, help="MicroModelSettings.minTokenProbability")
    p.add_argument("--report", help="write the full report as JSON")
    p.add_argument("--model", choices=sorted(MODELS),
                   help="score one specialist: predicted calls to the other domain's tools count as left to Qwen "
                        "(the rule router covers both domains, so this keeps the baseline comparison fair)")
    args = p.parse_args()
    global DOMAIN
    DOMAIN = MODELS[args.model] if args.model else None

    schema = load_schema()
    cases = read_jsonl(args.cases)
    micro = {str(r["id"]): r for r in read_jsonl(args.micro)}
    rules = {str(r["id"]): r for r in read_jsonl(args.rules)} if args.rules else None
    langs = sorted({c.get("lang", "unknown") for c in cases})
    shas = {r.get("model_sha256") for r in micro.values()}
    if len(shas) > 1:
        raise SystemExit("micro predictions come from more than one model file")
    report = {"model": args.model, "model_sha256": next(iter(shas), None), "cases_file_lines": len(cases),
              "cases_per_language": {lang: sum(1 for c in cases if c.get("lang", "unknown") == lang) for lang in langs}, "thresholds": {k: list(v) for k, v in THRESHOLDS.items()}, "min_mean": args.min_mean, "min_token": args.min_token,
              "overall": metrics(cases, micro, schema, args.min_mean, args.min_token), "per_lang": {}}
    for lang in langs:
        subset = [c for c in cases if c.get("lang", "unknown") == lang]
        report["per_lang"][lang] = metrics(subset, micro, schema, args.min_mean, args.min_token)
    if rules is not None:
        report["rules_overall"] = metrics(cases, rules, schema, 0.0, 0.0)
        report["rules_per_lang"] = {lang: metrics([c for c in cases if c.get("lang", "unknown") == lang], rules, schema, 0.0, 0.0)
                                    for lang in langs}
    overall = report["overall"]
    checks = {name: passes(overall[name], rule) for name, rule in THRESHOLDS.items()}
    if rules is not None:
        r = report["rules_overall"]
        checks["beats_rules"] = (overall["coverage"] or 0) > (r["coverage"] or 0) and (overall["precision"] or 0) >= (r["precision"] or 0)
    else:
        checks["beats_rules"] = False
    report["checks"] = checks
    report["adopt"] = all(checks.values())

    def fmt(v):
        return "  -   " if v is None else f"{v:6.3f}"

    header = f"{'':10} {'cases':>6} {'exact':>6} {'malf':>6} {'notmine':>7} {'wrongx':>6} {'clarify':>7} {'cover':>6} {'prec':>6}"
    print(header)
    rows = [("overall", overall)] + list(report["per_lang"].items())
    if rules is not None:
        rows += [("rules", report["rules_overall"])]
    for name, m in rows:
        print(f"{name:10} {m['cases']:6d} {fmt(m['exact_match'])} {fmt(m['malformed_rate'])} {fmt(m['not_mine_accuracy']):>7} "
              f"{fmt(m['wrong_execution_rate'])} {fmt(m['clarify_accuracy']):>7} {fmt(m['coverage'])} {fmt(m['precision'])}")
    print("checks:", ", ".join(f"{k}={'PASS' if v else 'FAIL'}" for k, v in checks.items()))
    print("ADOPT" if report["adopt"] else "DO NOT ADOPT (rules stay in charge)")
    if args.report:
        Path(args.report).parent.mkdir(parents=True, exist_ok=True)
        Path(args.report).write_text(json.dumps(report, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
