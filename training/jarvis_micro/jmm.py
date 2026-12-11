"""`.jmm` writer/reader (spec §6.3; Kotlin: core/.../micro/JmmFormat.kt)."""
import json
import struct
from pathlib import Path

import torch

MAGIC = b"JMM1"


def slot_names(n_layer):
    names = ["wte.weight", "wpe.weight"]
    for i in range(n_layer):
        p = f"h.{i}."
        for part in ("ln_1", "attn.c_attn", "attn.c_proj", "ln_2", "mlp.c_fc", "mlp.c_proj"):
            names += [p + part + ".weight", p + part + ".bias"]
    return names + ["ln_f.weight", "ln_f.bias", "lm_head.weight"]


def write(path, tensors, *, name, version, tools_hash, config, vocab, quantize=False, train_data_version=None, eval_summary=None):
    """tensors: {jmm name: float tensor}. Matrices become int8 + per-row float32 scale when quantize=True."""
    data = bytearray()
    entries = []
    for tensor_name in slot_names(config["n_layer"]):
        if tensor_name not in tensors:
            continue
        t = tensors[tensor_name].detach().float().cpu().contiguous()
        shape = list(t.shape)
        if quantize and t.dim() == 2:
            maxabs = t.abs().amax(dim=1)
            scale = torch.where(maxabs > 0, maxabs / 127.0, torch.zeros_like(maxabs))
            safe = torch.where(scale > 0, scale, torch.ones_like(scale))
            q = torch.where(scale[:, None] > 0, torch.round(t / safe[:, None]), torch.zeros_like(t)).clamp(-127, 127).to(torch.int8)
            offset = len(data)
            data += q.numpy().tobytes()
            scale_offset = len(data)
            data += scale.numpy().astype("<f4").tobytes()
            entries.append({"name": tensor_name, "shape": shape, "dtype": "int8", "offset": offset, "scale_offset": scale_offset})
        else:
            offset = len(data)
            data += t.numpy().astype("<f4").tobytes()
            entries.append({"name": tensor_name, "shape": shape, "dtype": "f32", "offset": offset})
    unknown = set(tensors) - set(slot_names(config["n_layer"]))
    if unknown:
        raise ValueError(f"tensors not in the .jmm layout: {sorted(unknown)}")
    header = {
        "name": name,
        "version": version,
        "arch": {"type": "gpt", "n_layer": config["n_layer"], "n_head": config["n_head"], "n_embd": config["n_embd"],
                 "block_size": config["block_size"], "vocab_size": len(vocab), "gelu": config.get("gelu", "erf"),
                 "ln_eps": config.get("ln_eps", 1e-5)},
        "vocab": list(vocab),
        "tools_hash": tools_hash,
        "dtype": "int8" if quantize else "f32",
        "tensors": entries,
    }
    if train_data_version:
        header["train_data_version"] = train_data_version
    if eval_summary:
        header["eval"] = eval_summary
    header_bytes = json.dumps(header, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    blob = MAGIC + struct.pack("<I", len(header_bytes)) + header_bytes + bytes(data)
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_bytes(blob)
    return len(blob)


def read(path):
    """Returns (header, {name: float tensor}) with int8 tensors dequantised. Used by tests."""
    blob = Path(path).read_bytes()
    if blob[:4] != MAGIC:
        raise ValueError("not a .jmm file")
    (length,) = struct.unpack("<I", blob[4:8])
    header = json.loads(blob[8:8 + length].decode("utf-8"))
    data = blob[8 + length:]
    tensors = {}
    for e in header["tensors"]:
        count = 1
        for n in e["shape"]:
            count *= n
        if e["dtype"] == "f32":
            t = torch.frombuffer(bytearray(data[e["offset"]:e["offset"] + 4 * count]), dtype=torch.float32)
        else:
            q = torch.frombuffer(bytearray(data[e["offset"]:e["offset"] + count]), dtype=torch.int8).float()
            rows = e["shape"][0]
            scale = torch.frombuffer(bytearray(data[e["scale_offset"]:e["scale_offset"] + 4 * rows]), dtype=torch.float32)
            t = (q.view(rows, -1) * scale[:, None]).reshape(-1)
        tensors[e["name"]] = t.reshape(e["shape"]).clone()
    return header, tensors


def rewrite_header(src, dst, update):
    """Copies a .jmm file with header = update(header). Tensor data and offsets are unchanged."""
    blob = Path(src).read_bytes()
    if blob[:4] != MAGIC:
        raise ValueError("not a .jmm file")
    (length,) = struct.unpack("<I", blob[4:8])
    header = update(json.loads(blob[8:8 + length].decode("utf-8")))
    header_bytes = json.dumps(header, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    Path(dst).write_bytes(MAGIC + struct.pack("<I", len(header_bytes)) + header_bytes + blob[8 + length:])
