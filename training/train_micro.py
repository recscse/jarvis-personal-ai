"""Train one micro-model on a generated dataset (docs/SPECIALIST_MODELS_SPEC.md §7.3).

    python training/train_micro.py --data training/out/data/phone-info --out training/out/models/phone-info

nanoGPT-style decoder, loss only on the output tokens (after <sep>), AdamW with warm-up and cosine decay, early stop on
dev exact-match. Writes <out>/checkpoint.pt (best dev exact-match) and <out>/train_report.json. Prints numbers only.
"""
import argparse
import json
import math
import os
import random
import sys
import time
from pathlib import Path

import torch

sys.path.insert(0, str(Path(__file__).resolve().parent))
from jarvis_micro.common import MAX_OUTPUT_CHARS, Vocab, load_alphabet, load_schema, read_jsonl, same_call, validate  # noqa: E402
from jarvis_micro.model import GPT, GPTConfig  # noqa: E402


def encode_example(vocab, row):
    prompt = [vocab.bos] + vocab.encode(row["input"]) + [vocab.sep]
    target = vocab.encode(row["output"]) + [vocab.eos]
    return prompt, target


def make_batch(examples, device):
    """x = sequence[:-1], y = sequence[1:] with prompt positions masked (-100); padded with <eos>/-100."""
    width = max(len(p) + len(t) for p, t in examples) - 1
    x = torch.full((len(examples), width), examples[0][1][-1], dtype=torch.long)
    y = torch.full((len(examples), width), -100, dtype=torch.long)
    for i, (prompt, target) in enumerate(examples):
        seq = prompt + target
        x[i, :len(seq) - 1] = torch.tensor(seq[:-1])
        labels = torch.tensor(seq[1:])
        labels[:len(prompt) - 1] = -100
        y[i, :len(seq) - 1] = labels
    return x.to(device), y.to(device)


@torch.no_grad()
def evaluate_dev(model, vocab, rows, schema, limit):
    model.eval()
    exact = malformed = 0
    sample = rows[:limit]
    for row in sample:
        prompt, _ = encode_example(vocab, row)
        out, _, _ = model.greedy(prompt, vocab.eos, MAX_OUTPUT_CHARS)
        text = vocab.decode(out)
        if validate(text, schema)[0] is None:
            malformed += 1
        elif same_call(text, row["output"], schema):
            exact += 1
    model.train()
    n = max(1, len(sample))
    return {"dev_exact_match": exact / n, "dev_malformed": malformed / n, "dev_evaluated": len(sample)}


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--data", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--layers", type=int, default=4)
    p.add_argument("--heads", type=int, default=4)
    p.add_argument("--embd", type=int, default=128)
    p.add_argument("--block", type=int, default=256)
    p.add_argument("--dropout", type=float, default=0.1)
    p.add_argument("--batch", type=int, default=256)
    p.add_argument("--lr", type=float, default=3e-4)
    p.add_argument("--weight-decay", type=float, default=0.1)
    p.add_argument("--epochs", type=float, default=10)
    p.add_argument("--max-steps", type=int, default=0, help="stop after this many steps (0 = use --epochs)")
    p.add_argument("--warmup", type=int, default=100)
    p.add_argument("--eval-every", type=int, default=250)
    p.add_argument("--eval-limit", type=int, default=400, help="dev examples decoded per evaluation")
    p.add_argument("--patience", type=int, default=4, help="evaluations without improvement before stopping")
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    p.add_argument("--threads", type=int, default=min(4, os.cpu_count() or 1),
                   help="CPU threads; more is often slower for models this small (measured 2026-12-11)")
    args = p.parse_args()

    torch.set_num_threads(args.threads)
    torch.manual_seed(args.seed)
    random.seed(args.seed)
    data, out = Path(args.data), Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    manifest = json.loads((data / "manifest.json").read_text(encoding="utf-8"))
    schema = load_schema()
    if manifest["tools_hash"] != schema["tools_hash"]:
        raise SystemExit("dataset was generated for a different tool list; regenerate it")
    vocab = Vocab(load_alphabet())
    train_rows, dev_rows = read_jsonl(data / "train.jsonl"), read_jsonl(data / "dev.jsonl")
    random.Random(args.seed).shuffle(dev_rows)
    train = [encode_example(vocab, r) for r in train_rows]
    longest = max(len(p_) + len(t) for p_, t in train)
    if longest > args.block:
        raise SystemExit(f"an example has {longest} tokens; block size is {args.block}")

    config = GPTConfig(vocab_size=len(vocab), n_layer=args.layers, n_head=args.heads, n_embd=args.embd,
                       block_size=args.block, dropout=args.dropout)
    model = GPT(config).to(args.device)
    decay = [p_ for n, p_ in model.named_parameters() if p_.dim() >= 2]
    no_decay = [p_ for n, p_ in model.named_parameters() if p_.dim() < 2]
    optimizer = torch.optim.AdamW([{"params": decay, "weight_decay": args.weight_decay},
                                   {"params": no_decay, "weight_decay": 0.0}], lr=args.lr, betas=(0.9, 0.95))
    steps_per_epoch = math.ceil(len(train) / args.batch)
    total = args.max_steps or int(args.epochs * steps_per_epoch)

    def lr_at(step):
        if step < args.warmup:
            return args.lr * (step + 1) / args.warmup
        progress = (step - args.warmup) / max(1, total - args.warmup)
        return args.lr * (0.1 + 0.9 * 0.5 * (1 + math.cos(math.pi * min(1.0, progress))))

    print(f"params={model.num_params()} train={len(train)} dev={len(dev_rows)} steps={total} device={args.device}", flush=True)
    order_rng = random.Random(args.seed)
    order = list(range(len(train)))
    best, bad_evals, history, step, start, first_loss = -1.0, 0, [], 0, time.time(), None
    while step < total:
        order_rng.shuffle(order)
        for i in range(0, len(order), args.batch):
            if step >= total:
                break
            x, y = make_batch([train[j] for j in order[i:i + args.batch]], args.device)
            for group in optimizer.param_groups:
                group["lr"] = lr_at(step)
            _, loss = model(x, y)
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            step += 1
            if first_loss is None:
                first_loss = round(loss.item(), 5)
            if step % args.eval_every == 0 or step == total:
                metrics = evaluate_dev(model, vocab, dev_rows, schema, args.eval_limit)
                metrics.update(step=step, loss=round(loss.item(), 5), seconds=round(time.time() - start, 1))
                history.append(metrics)
                print(json.dumps(metrics), flush=True)
                if metrics["dev_exact_match"] > best:
                    best, bad_evals = metrics["dev_exact_match"], 0
                    torch.save({"config": config.to_dict(), "state_dict": model.state_dict(), "alphabet": vocab.entries,
                                "tools_hash": schema["tools_hash"], "model": manifest["model"],
                                "train_data_version": manifest["train_data_version"], "dev": metrics}, out / "checkpoint.pt")
                else:
                    bad_evals += 1
                    if bad_evals >= args.patience:
                        print("early stop: dev exact-match stopped improving")
                        step = total
                        break
    report = {"model": manifest["model"], "train_data_version": manifest["train_data_version"], "params": model.num_params(),
              "best_dev_exact_match": best, "first_loss": first_loss, "history": history, "args": vars(args)}
    (out / "train_report.json").write_text(json.dumps(report, indent=1) + "\n", encoding="utf-8")
    print(f"best dev exact-match {best:.4f}; checkpoint {out / 'checkpoint.pt'}")


if __name__ == "__main__":
    main()
