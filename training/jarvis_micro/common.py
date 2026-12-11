"""Shared definitions for the micro-model training pipeline (docs/SPECIALIST_MODELS_SPEC.md §6-§7).

Everything here mirrors app code and is checked against fixtures the Kotlin tests also check:
- the tool list comes from the committed schema export (core/src/test/resources/tool-schema/jarvis-tools-v1.json),
- the alphabet from training/fixtures/alphabet-v1.json (= MicroAlphabet.V1),
- normalize() mirrors normalizeUtterance (TurnRouter.kt),
- canonical() mirrors ToolCallJson.canonical and validate() mirrors ToolCallParser.
"""
import json
import re
import unicodedata
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCHEMA_PATH = REPO / "core" / "src" / "test" / "resources" / "tool-schema" / "jarvis-tools-v1.json"
FIXTURES = REPO / "training" / "fixtures"
TEMPLATES = REPO / "training" / "templates"

BOS, SEP, EOS, UNK = "<bos>", "<sep>", "<eos>", "<unk>"
QWEN = '{"route":"qwen"}'
MAX_INPUT_CHARS = 160
MAX_OUTPUT_CHARS = 128
MODELS = {"phone-info": "PHONE_INFO", "phone-control": "PHONE_CONTROL"}


def load_schema(path=SCHEMA_PATH):
    data = json.loads(Path(path).read_text(encoding="utf-8"))
    return {"tools_hash": data["tools_hash"], "tools": {t["name"]: t for t in data["tools"]}}


def load_alphabet():
    return json.loads((FIXTURES / "alphabet-v1.json").read_text(encoding="utf-8"))["alphabet"]


# --- normalisation (mirrors normalizeUtterance) -------------------------------------------------------------------

_APOSTROPHES = re.compile("['’`]")
_JAVA_WHITESPACE = re.compile("[ \t\n\x0b\f\r]+")  # Java's default \s


def normalize(text):
    text = _APOSTROPHES.sub("", text.lower())
    text = "".join(" " if unicodedata.category(c)[0] in "PS" else c for c in text)
    return _JAVA_WHITESPACE.sub(" ", text).strip()


# --- tokens -----------------------------------------------------------------------------------------------------------

class Vocab:
    def __init__(self, entries):
        self.entries = list(entries)
        self.index = {e: i for i, e in enumerate(self.entries)}
        self.bos, self.sep, self.eos, self.unk = (self.index[s] for s in (BOS, SEP, EOS, UNK))

    def __len__(self):
        return len(self.entries)

    def encode(self, text):
        return [self.index.get(ch, self.unk) for ch in text]

    def decode(self, ids):
        return "".join(self.entries[i] for i in ids if self.entries[i] not in (BOS, SEP, EOS, UNK, "<pad>"))

    def unknown_chars(self, text):
        return sorted({ch for ch in text if ch not in self.index})


# --- canonical tool-call text (mirrors ToolCallJson) -----------------------------------------------------------------

def quote(value):
    out = ['"']
    for c in value:
        if c == '"':
            out.append('\\"')
        elif c == "\\":
            out.append("\\\\")
        elif c < " ":
            out.append("\\u%04x" % ord(c))
        else:
            out.append(c)
    out.append('"')
    return "".join(out)


RAW_TYPES = {"INT", "DURATION_SECONDS", "BOOLEAN"}


def canonical(call, schema):
    """call: {"route":"qwen"} | {"tool":t,"clarify":a} | {"tool":t,"args":{name: value-as-string}}."""
    if "route" in call:
        return QWEN
    tool = schema["tools"][call["tool"]]
    if "clarify" in call:
        return '{"tool":%s,"clarify":%s}' % (quote(tool["name"]), quote(call["clarify"]))
    parts = []
    for arg in tool["args"]:
        if arg["name"] in call.get("args", {}):
            value = str(call["args"][arg["name"]])
            parts.append(quote(arg["name"]) + ":" + (value if arg["type"] in RAW_TYPES else quote(value)))
    return '{"tool":%s,"args":{%s}}' % (quote(tool["name"]), ",".join(parts))


# --- validation (mirrors ToolCallParser + ArgumentNormalizer) ---------------------------------------------------------

_TIME = re.compile(r"(\d{1,2}):(\d{2})")
_INT = re.compile(r"-?\d{1,9}")


def _normalize_arg(spec, raw):
    t = spec["type"]
    if t in ("STRING", "APP_NAME"):
        v = raw.strip()
        ok = v and len(v) <= spec.get("max_length", 64) and not any(unicodedata.category(c) == "Cc" for c in v)
        return v if ok else None
    if t in ("INT", "DURATION_SECONDS"):
        if not _INT.fullmatch(raw):
            return None
        n = int(raw)
        lo = spec.get("min", 1 if t == "DURATION_SECONDS" else -(2 ** 31))
        hi = spec.get("max", 86400 if t == "DURATION_SECONDS" else 2 ** 31 - 1)
        return str(n) if lo <= n <= hi else None
    if t == "TIME_OF_DAY":
        m = _TIME.fullmatch(raw)
        if not m:
            return None
        h, mi = int(m.group(1)), int(m.group(2))
        return "%02d:%02d" % (h, mi) if 0 <= h <= 23 and 0 <= mi <= 59 else None
    if t == "BOOLEAN":
        return raw if raw in ("true", "false") else None
    if t == "ENUM":
        return raw if raw in spec["values"] else None
    return None


def validate(text, schema, max_chars=256):
    """Returns (call, None) for an accepted call or (None, rejection_code) like ToolCallParser."""
    text = text.strip()
    if not text:
        return None, "EMPTY"
    if len(text) > max_chars:
        return None, "TOO_LONG"
    try:
        root = json.loads(text)
    except ValueError:
        return None, "MALFORMED_JSON"
    if not isinstance(root, dict):
        return None, "NOT_AN_OBJECT"
    if "route" in root:
        if set(root) != {"route"}:
            return None, "UNEXPECTED_FIELD"
        return ({"route": "qwen"}, None) if root["route"] == "qwen" else (None, "UNKNOWN_ROUTE")
    if "clarify" in root:
        if set(root) != {"tool", "clarify"}:
            return None, "UNEXPECTED_FIELD"
        tool = schema["tools"].get(root["tool"]) if isinstance(root["tool"], str) else None
        if tool is None:
            return None, "UNKNOWN_TOOL"
        arg = next((a for a in tool["args"] if a["name"] == root["clarify"]), None)
        if arg is None or not arg["required"]:
            return None, "INVALID_CLARIFY"
        return {"tool": tool["name"], "clarify": arg["name"]}, None
    if "tool" not in root:
        return None, "UNEXPECTED_FIELD"
    if not set(root) <= {"tool", "args"}:
        return None, "UNEXPECTED_FIELD"
    tool = schema["tools"].get(root["tool"]) if isinstance(root["tool"], str) else None
    if tool is None:
        return None, "UNKNOWN_TOOL"
    raw_args = root.get("args", {})
    if not isinstance(raw_args, dict):
        return None, "INVALID_ARGUMENT_VALUE"
    specs = {a["name"]: a for a in tool["args"]}
    if any(k not in specs for k in raw_args):
        return None, "UNKNOWN_ARGUMENT"
    if any(a["required"] and a["name"] not in raw_args for a in tool["args"]):
        return None, "MISSING_ARGUMENT"
    args = {}
    for name, value in raw_args.items():
        if isinstance(value, bool):
            raw = "true" if value else "false"
        elif isinstance(value, (int, str)):
            raw = str(value)
        else:
            return None, "INVALID_ARGUMENT_VALUE"
        normalized = _normalize_arg(specs[name], raw)
        if normalized is None:
            return None, "INVALID_ARGUMENT_VALUE"
        args[name] = normalized
    return {"tool": tool["name"], "args": args}, None


def same_call(a_text, b_text, schema):
    """Semantic equality of two tool-call texts (both must validate)."""
    a, _ = validate(a_text, schema)
    b, _ = validate(b_text, schema)
    return a is not None and b is not None and canonical(a, schema) == canonical(b, schema)


def read_jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def write_jsonl(path, rows):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        for row in rows:
            f.write(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n")
