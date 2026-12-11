"""Export a trained checkpoint to `.jmm` files plus a golden-logits fixture (spec §6.3, §6.4).

    python training/export_jmm.py --checkpoint training/out/models/phone-info/checkpoint.pt --version 2026.12.1

Writes <name>.jmm (float32), <name>-int8.jmm and <name>.golden.json next to the checkpoint (or into --out). Then check
that the app's Kotlin runtime reproduces the PyTorch logits before importing the model on the phone:

    ./gradlew :core:verifyMicroModel -Pmodel=<name>.jmm -Pfixture=<name>.golden.json
"""
import argparse
import json
import sys
from pathlib import Path

import torch

sys.path.insert(0, str(Path(__file__).resolve().parent))
from jarvis_micro import jmm  # noqa: E402
from jarvis_micro.common import MAX_OUTPUT_CHARS, Vocab, load_schema  # noqa: E402
from jarvis_micro.model import GPT, GPTConfig  # noqa: E402

# Fixed, non-personal probe inputs for the golden fixture (already normalised).
GOLDEN_INPUTS = ["battery kitni hai", "set an alarm for 6 am", "बैटरी कितनी है", "who wrote the ramayana", "youtube kholo"]


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--checkpoint", required=True)
    p.add_argument("--version", required=True, help="model version recorded in the file, e.g. 2026.12.1")
    p.add_argument("--out", help="output directory (default: the checkpoint's directory)")
    args = p.parse_args()

    ckpt = torch.load(args.checkpoint, map_location="cpu", weights_only=False)
    schema = load_schema()
    if ckpt["tools_hash"] != schema["tools_hash"]:
        raise SystemExit("checkpoint was trained for a different tool list; retrain it")
    config = GPTConfig(**ckpt["config"])
    model = GPT(config)
    model.load_state_dict(ckpt["state_dict"])
    model.eval()
    vocab = Vocab(ckpt["alphabet"])
    out = Path(args.out or Path(args.checkpoint).parent)
    name = ckpt["model"]
    tensors = model.jmm_tensors()
    common = dict(name=name, version=args.version, tools_hash=ckpt["tools_hash"], config=ckpt["config"], vocab=vocab.entries,
                  train_data_version=ckpt["train_data_version"],
                  eval_summary={"dev_exact_match": round(ckpt["dev"]["dev_exact_match"], 4)})
    sizes = {
        "f32": jmm.write(out / f"{name}.jmm", tensors, quantize=False, **common),
        "int8": jmm.write(out / f"{name}-int8.jmm", tensors, quantize=True, **common),
    }
    cases = []
    with torch.no_grad():
        for text in GOLDEN_INPUTS:
            prompt = [vocab.bos] + vocab.encode(text) + [vocab.sep]
            generated, _, _ = model.greedy(prompt, vocab.eos, min(MAX_OUTPUT_CHARS, 48))
            tokens = (prompt + generated)[: config.block_size]
            logits, _ = model(torch.tensor([tokens]))
            cases.append({"tokens": tokens, "logits": [[float(f"{v:.8g}") for v in row] for row in logits[0].tolist()]})
    (out / f"{name}.golden.json").write_text(json.dumps({"model": name, "version": args.version, "cases": cases}) + "\n",
                                             encoding="utf-8")
    print(f"wrote {out / (name + '.jmm')} ({sizes['f32']} bytes), {out / (name + '-int8.jmm')} ({sizes['int8']} bytes), "
          f"{out / (name + '.golden.json')}")
    print(f"verify: ./gradlew :core:verifyMicroModel -Pmodel=\"{(out / (name + '.jmm')).resolve()}\" "
          f"-Pfixture=\"{(out / (name + '.golden.json')).resolve()}\"")


if __name__ == "__main__":
    main()
