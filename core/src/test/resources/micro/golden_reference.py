"""PyTorch reference for the Kotlin micro-model runtime golden test (docs/SPECIALIST_MODELS_SPEC.md §6.4).

This is test tooling, not training code: it builds tiny nanoGPT-style models whose weights come from a fixed integer
hash of (tensor name, index) -- the same formula is re-implemented in MicroGptGoldenTest.kt -- runs a full-sequence
PyTorch forward pass and writes the expected logits and greedy tokens to golden_logits.json. No weights are written.

Regenerate (from the repository root):  python core/src/test/resources/micro/golden_reference.py
"""
import json
import math
import os

import torch
import torch.nn.functional as F

VOCAB = ["<bos>", "<sep>", "<eos>", "<unk>"] + list("abcdefghiklmnoprstuy ") + list('{}":,_') + list("बैटरीकितन")

CASES = [
    dict(name="tied_erf_bias", n_layer=2, n_head=2, n_embd=16, block_size=32, gelu="erf", bias=True, tied=True,
         input="battery kitni hai"),
    dict(name="untied_tanh_nobias", n_layer=1, n_head=4, n_embd=16, block_size=24, gelu="tanh", bias=False, tied=False,
         input="बैटरी कितनी है?"),
]
GREEDY_STEPS = 6
LN_EPS = 1e-5


def fnv1a32(text):
    h = 0x811C9DC5
    for b in text.encode("utf-8"):
        h = ((h ^ b) * 0x01000193) & 0xFFFFFFFF
    return h


def fmix32(h):
    h ^= h >> 16
    h = (h * 0x85EBCA6B) & 0xFFFFFFFF
    h ^= h >> 13
    h = (h * 0xC2B2AE35) & 0xFFFFFFFF
    h ^= h >> 16
    return h


def golden_value(name, index):
    u = fmix32((fnv1a32(name) + index * 0x9E3779B9) & 0xFFFFFFFF) / 4294967296.0 - 0.5
    if ".ln_" in name or name.startswith("ln_f"):
        return 1.0 + 0.2 * u if name.endswith(".weight") else 0.2 * u
    return 0.5 * u


def slots(c):
    d, V = c["n_embd"], len(VOCAB)
    s = [("wte.weight", [V, d]), ("wpe.weight", [c["block_size"], d])]
    for i in range(c["n_layer"]):
        p = f"h.{i}."
        s += [(p + "ln_1.weight", [d]), (p + "ln_1.bias", [d]),
              (p + "attn.c_attn.weight", [3 * d, d]), (p + "attn.c_attn.bias", [3 * d]),
              (p + "attn.c_proj.weight", [d, d]), (p + "attn.c_proj.bias", [d]),
              (p + "ln_2.weight", [d]), (p + "ln_2.bias", [d]),
              (p + "mlp.c_fc.weight", [4 * d, d]), (p + "mlp.c_fc.bias", [4 * d]),
              (p + "mlp.c_proj.weight", [d, 4 * d]), (p + "mlp.c_proj.bias", [d])]
    s += [("ln_f.weight", [d]), ("ln_f.bias", [d]), ("lm_head.weight", [V, d])]
    return [(n, shape) for n, shape in s
            if not (n.endswith(".bias") and not c["bias"]) and not (n == "lm_head.weight" and c["tied"])]


def weights(c):
    out = {}
    for name, shape in slots(c):
        count = math.prod(shape)
        out[name] = torch.tensor([golden_value(name, i) for i in range(count)], dtype=torch.float32).reshape(shape)
    return out


def forward(w, c, tokens):
    d, nh = c["n_embd"], c["n_head"]
    T = len(tokens)
    idx = torch.tensor(tokens)
    x = w["wte.weight"][idx] + w["wpe.weight"][:T]
    for i in range(c["n_layer"]):
        p = f"h.{i}."
        h = F.layer_norm(x, (d,), w[p + "ln_1.weight"], w.get(p + "ln_1.bias"), LN_EPS)
        qkv = F.linear(h, w[p + "attn.c_attn.weight"], w.get(p + "attn.c_attn.bias"))
        q, k, v = qkv.split(d, dim=-1)
        q, k, v = (t.view(T, nh, d // nh).transpose(0, 1) for t in (q, k, v))
        y = F.scaled_dot_product_attention(q, k, v, is_causal=True).transpose(0, 1).reshape(T, d)
        x = x + F.linear(y, w[p + "attn.c_proj.weight"], w.get(p + "attn.c_proj.bias"))
        h = F.layer_norm(x, (d,), w[p + "ln_2.weight"], w.get(p + "ln_2.bias"), LN_EPS)
        h = F.gelu(F.linear(h, w[p + "mlp.c_fc.weight"], w.get(p + "mlp.c_fc.bias")),
                   approximate="none" if c["gelu"] == "erf" else "tanh")
        x = x + F.linear(h, w[p + "mlp.c_proj.weight"], w.get(p + "mlp.c_proj.bias"))
    x = F.layer_norm(x, (d,), w["ln_f.weight"], w.get("ln_f.bias"), LN_EPS)
    return F.linear(x, w.get("lm_head.weight", w["wte.weight"]))


def encode(text):
    index = {t: i for i, t in enumerate(VOCAB)}
    return [index.get(ch, VOCAB.index("<unk>")) for ch in text]


def main():
    torch.set_grad_enabled(False)
    cases = []
    for c in CASES:
        w = weights(c)
        tokens = [VOCAB.index("<bos>")] + encode(c["input"]) + [VOCAB.index("<sep>")]
        logits = forward(w, c, tokens)
        seq, greedy, min_margin = list(tokens), [], float("inf")
        for _ in range(GREEDY_STEPS):
            last = forward(w, c, seq)[-1]
            top = torch.topk(last, 2).values
            min_margin = min(min_margin, float(top[0] - top[1]))
            nxt = int(torch.argmax(last))
            greedy.append(nxt)
            seq.append(nxt)
        assert min_margin > 1e-3, f"{c['name']}: greedy margin {min_margin} too small for a stable test"
        cases.append(dict(case=c, vocab=VOCAB, tokens=tokens,
                          logits=[[float(f"{v:.8g}") for v in row] for row in logits.tolist()],
                          greedy=greedy, greedy_min_margin=round(min_margin, 6)))
    out = dict(generator="golden_reference.py", torch=torch.__version__.split("+")[0], ln_eps=LN_EPS, cases=cases)
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "golden_logits.json")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(out, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print("wrote", path)


if __name__ == "__main__":
    main()
