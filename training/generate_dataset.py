"""Deterministic synthetic dataset for one specialist (docs/SPECIALIST_MODELS_SPEC.md §7.1).

    python training/generate_dataset.py --model phone-info --seed 1 --count 30000 --out training/out/data/phone-info

Writes train.jsonl, dev.jsonl and manifest.json. Every line is {"input", "output", "lang", "kind", "tool"}; `input` is
already normalised like the app does (normalizeUtterance) and `output` is the canonical tool-call text. Same arguments,
same templates and same schema always give byte-identical files; `train_data_version` records that combination.
Data is synthetic only: no contacts, messages or other personal data are used (spec §9).
"""
import argparse
import hashlib
import json
import random
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from jarvis_micro.common import (MAX_INPUT_CHARS, MAX_OUTPUT_CHARS, MODELS, QWEN, TEMPLATES, Vocab, canonical,  # noqa: E402
                                 load_alphabet, load_schema, normalize, validate, write_jsonl)

LANG_WEIGHTS = {"en": 0.35, "hinglish": 0.40, "hi": 0.25}
SHARE_POSITIVE, SHARE_NEGATIVE = 0.70, 0.20  # the rest are other-domain commands labelled qwen
CLARIFY_SHARE = 0.12
DEV_PERCENT = 5
DEVANAGARI_DIGITS = str.maketrans("0123456789", "०१२३४५६७८९")


# --- slot generators: each returns (spoken text, argument value as string) -------------------------------------------

def _pm(h):
    return h % 12 + 12


def time_of_day(lang, rng, slots):
    if lang != "en" and rng.random() < 0.2:
        lang = "en"  # people mix English times into Hindi/Hinglish
    if lang == "en":
        kind = rng.choice(["ampm", "ampm", "ampm_min", "morning", "evening", "night", "afternoon", "half_past", "noon_midnight"])
        h = rng.randint(1, 12)
        if kind == "ampm":
            mer = rng.choice(["am", "pm"])
            hh = (h % 12) if mer == "am" else _pm(h)
            return rng.choice([f"{h} {mer}", f"{h}{mer}", f"{h} {'a m' if mer == 'am' else 'p m'}"]), "%02d:00" % hh
        if kind == "ampm_min":
            mer, mm = rng.choice(["am", "pm"]), rng.choice([5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55])
            hh = (h % 12) if mer == "am" else _pm(h)
            return f"{h}:{mm:02d} {mer}", "%02d:%02d" % (hh, mm)
        if kind == "morning":
            h = rng.randint(4, 11)
            return f"{h} in the morning", "%02d:00" % h
        if kind == "evening":
            h = rng.randint(4, 9)
            return f"{h} in the evening", "%02d:00" % (h + 12)
        if kind == "night":
            h = rng.randint(8, 11)
            return f"{h} at night", "%02d:00" % (h + 12)
        if kind == "afternoon":
            h = rng.choice([12, 1, 2, 3, 4])
            return f"{h} in the afternoon", "%02d:00" % (12 if h == 12 else h + 12)
        if kind == "half_past":
            h = rng.randint(5, 10)
            return (f"half past {h} in the morning", "%02d:30" % h) if rng.random() < 0.5 else (f"half past {h} in the evening", "%02d:30" % _pm(h))
        return ("noon", "12:00") if rng.random() < 0.5 else ("midnight", "00:00")
    # Hinglish / Hindi: period word, optional saade/sawa/paune, hour, "baje".
    period = rng.choice(["subah", "subah", "dopahar", "shaam", "shaam", "raat"])
    hours = {"subah": range(4, 12), "dopahar": [12, 1, 2, 3], "shaam": range(4, 9), "raat": [8, 9, 10, 11, 12]}[period]
    h = rng.choice(list(hours))

    def to24(hour):
        if period == "subah":
            return hour
        if period == "dopahar":
            return 12 if hour == 12 else hour + 12
        if period == "shaam":
            return hour + 12
        return 0 if hour == 12 else hour + 12

    modifier = rng.choice([None, None, None, "saade", "sawa", "paune"])
    if modifier == "saade" and h < 3:
        modifier = None
    if modifier is None:
        value = "%02d:00" % to24(h)
    elif modifier == "saade":
        value = "%02d:30" % to24(h)
    elif modifier == "sawa":
        value = "%02d:15" % to24(h)
    else:
        value = "%02d:45" % ((to24(h) - 1) % 24)
    if lang == "hi":
        words = {"subah": "सुबह", "dopahar": "दोपहर", "shaam": "शाम", "raat": "रात", "saade": "साढ़े", "sawa": "सवा", "paune": "पौने"}
        number = str(h).translate(DEVANAGARI_DIGITS) if rng.random() < 0.3 else str(h)
        core = " ".join(w for w in [words[modifier] if modifier else None, number, "बजे"] if w)
        p = words[period]
    else:
        core = " ".join(w for w in [modifier, str(h), rng.choice(["baje", "baje", "bje"])] if w)
        p = period
    form = rng.choice(["{p} {c}", "{p} {c}", "{c} {p}", "{p} ke {c}" if lang != "hi" else "{p} के {c}"])
    return form.format(p=p, c=core), value


def duration(lang, rng, slots):
    if lang != "en" and rng.random() < 0.15:
        lang = "en"
    r = rng.random()
    if lang == "en":
        if r < 0.45:
            n = rng.randint(1, 90)
            return rng.choice([f"{n} minutes" if n > 1 else "1 minute", f"{n} min", f"{n} mins"]), str(n * 60)
        if r < 0.6:
            n = rng.choice([5, 10, 15, 20, 30, 45, 60, 90])
            return f"{n} seconds", str(n)
        if r < 0.75:
            n = rng.randint(1, 5)
            return (f"{n} hours" if n > 1 else rng.choice(["1 hour", "an hour", "one hour"])), str(n * 3600)
        if r < 0.85:
            return rng.choice([("half an hour", "1800"), ("an hour and a half", "5400"), ("quarter of an hour", "900")])
        h, m = rng.randint(1, 3), rng.choice([10, 15, 20, 30, 45])
        return f"{h} hour {m} minutes" if h == 1 else f"{h} hours {m} minutes", str(h * 3600 + m * 60)
    if lang == "hinglish":
        if r < 0.5:
            n = rng.randint(1, 90)
            return rng.choice([f"{n} minute", f"{n} min", f"{n} minute"]), str(n * 60)
        if r < 0.65:
            n = rng.choice([10, 15, 20, 30, 45, 60, 90])
            return f"{n} second", str(n)
        if r < 0.8:
            n = rng.randint(1, 5)
            return (f"{n} ghante" if n > 1 else rng.choice(["1 ghanta", "ek ghanta"])), str(n * 3600)
        return rng.choice([("aadha ghanta", "1800"), ("dedh ghanta", "5400"), ("dhai ghante", "9000")])
    if r < 0.5:
        n = rng.randint(1, 90)
        number = str(n).translate(DEVANAGARI_DIGITS) if rng.random() < 0.3 else str(n)
        return f"{number} मिनट", str(n * 60)
    if r < 0.65:
        n = rng.choice([10, 15, 20, 30, 45])
        return f"{n} सेकंड", str(n)
    if r < 0.8:
        n = rng.randint(1, 5)
        return (f"{n} घंटे" if n > 1 else "एक घंटा"), str(n * 3600)
    return rng.choice([("आधा घंटा", "1800"), ("डेढ़ घंटा", "5400"), ("ढाई घंटे", "9000")])


def app_name(lang, rng, slots):
    if rng.random() < 0.3:
        name = "".join(rng.choice(slots["synthetic_app_name_syllables"]) for _ in range(rng.randint(2, 3)))
        return name, name
    latin, devanagari = rng.choice(slots["app_names"])
    if lang == "hi" and devanagari and rng.random() < 0.7:
        return devanagari, devanagari
    return latin, latin


def alarm_label(lang, rng, slots):
    label = rng.choice(slots["alarm_labels"][lang])
    return label, label


GENERATORS = {"time_of_day": time_of_day, "duration": duration, "app_name": app_name, "alarm_label": alarm_label}


# --- assembly ---------------------------------------------------------------------------------------------------------

def load_templates():
    tools = {}
    for path in sorted((TEMPLATES / "tools").glob("*.json")):
        data = json.loads(path.read_text(encoding="utf-8"))
        tools[data["tool"]] = data["variants"]
    return (tools, json.loads((TEMPLATES / "slots.json").read_text(encoding="utf-8")),
            json.loads((TEMPLATES / "negatives.json").read_text(encoding="utf-8")),
            json.loads((TEMPLATES / "noise.json").read_text(encoding="utf-8")))


def pick_lang(rng, available):
    langs = [l for l in LANG_WEIGHTS if l in available]
    return rng.choices(langs, weights=[LANG_WEIGHTS[l] for l in langs])[0]


def tool_example(tool, variants, rng, slots, schema):
    clarify = [v for v in variants if "clarify" in v]
    invoke = [v for v in variants if "clarify" not in v]
    variant = rng.choice(clarify) if clarify and rng.random() < CLARIFY_SHARE else rng.choice(invoke)
    lang = pick_lang(rng, variant["phrasings"])
    text = rng.choice(variant["phrasings"][lang])
    if "clarify" in variant:
        return text, canonical({"tool": tool, "clarify": variant["clarify"]}, schema), lang, "clarify"
    args = dict(variant.get("args", {}))
    for arg, generator in variant.get("slots", {}).items():
        if "{" + arg + "}" in text:
            spoken, value = GENERATORS[generator](lang, rng, slots)
            text = text.replace("{" + arg + "}", spoken)
            args[arg] = value
    return text, canonical({"tool": tool, "args": args}, schema), lang, "invoke"


def negative_example(rng, negatives):
    lang = pick_lang(rng, negatives["phrasings"])
    if rng.random() < 0.3:
        text = rng.choice(negatives["topic_phrasings"][lang]).replace("{topic}", rng.choice(negatives["topics"][lang]))
    else:
        text = rng.choice(negatives["phrasings"][lang])
    return text, QWEN, lang, "qwen"


def add_noise(text, lang, rng, noise):
    if rng.random() < noise["typo_probability"]:
        options = [(a, b) for a, b in noise["typos"] if a in text]
        if options:
            a, b = rng.choice(options)
            text = text.replace(a, b, 1)
    if rng.random() < noise["prefix_probability"]:
        text = rng.choice(noise["prefixes"][lang]) + " " + text
    if rng.random() < noise["suffix_probability"]:
        text = text + " " + rng.choice(noise["suffixes"][lang])
    if rng.random() < 0.3:
        text = text.capitalize() + rng.choice(["", "?", ".", "!"])  # normalisation must undo this
    return normalize(text)


def data_version(model, seed, count, schema):
    digest = hashlib.sha256()
    for path in sorted(TEMPLATES.rglob("*.json")):
        digest.update(path.relative_to(TEMPLATES).as_posix().encode() + b"\0" + path.read_bytes())
    digest.update(Path(__file__).read_bytes())
    digest.update(f"{model}|{seed}|{count}|{schema['tools_hash']}".encode())
    return f"{model}-s{seed}-n{count}-{digest.hexdigest()[:12]}"


def generate(model, seed, count):
    schema = load_schema()
    vocab = Vocab(load_alphabet())
    tools, slots, negatives, noise = load_templates()
    domain = MODELS[model]
    mine = sorted(t for t, spec in schema["tools"].items() if spec["domain"] == domain)
    others = sorted(t for t, spec in schema["tools"].items() if spec["domain"] != domain)
    missing = [t for t in schema["tools"] if t not in tools]
    if missing:
        raise SystemExit(f"no templates for tools: {missing}")
    rng = random.Random(seed)
    rows = []
    for i in range(count):
        r = rng.random()
        if r < SHARE_POSITIVE:
            tool = mine[i % len(mine)]
            text, output, lang, kind = tool_example(tool, tools[tool], rng, slots, schema)
        elif r < SHARE_POSITIVE + SHARE_NEGATIVE:
            text, output, lang, kind = negative_example(rng, negatives)
            tool = None
        else:
            other = rng.choice(others)
            text, _, lang, _ = tool_example(other, tools[other], rng, slots, schema)
            output, kind, tool = QWEN, "other_domain", None
        text = add_noise(text, lang, rng, noise)
        call, rejection = validate(output, schema)
        assert call is not None, (output, rejection)
        if not text or len(text) > MAX_INPUT_CHARS or len(output) > MAX_OUTPUT_CHARS or vocab.unknown_chars(text + output):
            continue
        rows.append({"input": text, "output": output, "lang": lang, "kind": kind, "tool": tool})
    # An input must never map to two different outputs.
    outputs = {}
    for row in rows:
        outputs.setdefault(row["input"], set()).add(row["output"])
    conflicts = {k for k, v in outputs.items() if len(v) > 1}
    rows = [row for row in rows if row["input"] not in conflicts]
    train, dev = [], []
    for row in rows:
        bucket = int(hashlib.sha256(row["input"].encode("utf-8")).hexdigest(), 16) % 100
        (dev if bucket < DEV_PERCENT else train).append(row)
    return train, dev, {"conflicting_inputs_dropped": len(conflicts), "tools": mine, "tools_hash": schema["tools_hash"],
                        "train_data_version": data_version(model, seed, count, schema)}


def summarize(rows):
    summary = {}
    for row in rows:
        key = f"{row['lang']}:{row['tool'] or row['kind']}"
        summary[key] = summary.get(key, 0) + 1
    return dict(sorted(summary.items()))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--model", choices=sorted(MODELS), required=True)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--count", type=int, default=30000)
    parser.add_argument("--out", required=True, help="output directory (keep it in training/out/ or outside the repository)")
    args = parser.parse_args()
    train, dev, info = generate(args.model, args.seed, args.count)
    out = Path(args.out)
    write_jsonl(out / "train.jsonl", train)
    write_jsonl(out / "dev.jsonl", dev)
    manifest = {"model": args.model, "seed": args.seed, "count": args.count, "train": len(train), "dev": len(dev),
                "unique_inputs": len({r["input"] for r in train + dev}), **info, "per_lang_tool": summarize(train + dev)}
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"{info['train_data_version']}: train={len(train)} dev={len(dev)} unique={manifest['unique_inputs']} "
          f"conflicts_dropped={info['conflicting_inputs_dropped']}")


if __name__ == "__main__":
    main()
