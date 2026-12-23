"""Train BoardNet (new, separate from train.py / train_sections.py):

    python training/train_board.py --out models/boardnet --epochs 20 --epoch-size 8000 --size 512 --batch 16
    python training/train_board.py --smoke        # a few CPU steps to check that everything runs

Photos are labelled on the fly from their four corner clicks (board_labels) with random camera and colour changes, so every
epoch shows every photo from a new "camera". The checkpoint with the best moved-camera section accuracy is kept as
board_best.pt (a dict with 'model'); board_last.pt is written every epoch and resumed with --resume.
Colab/Kaggle: needs only this folder's .py files plus Screenshots (or a zip of the reviewed photos) and models/board_manifest.json.
"""
import argparse
import json
import os
import random
import sys
import time

import torch
from torch.utils.data import DataLoader, Subset

sys.path.insert(0, os.path.dirname(__file__))
import board_data  # noqa: E402
import board_model as bm  # noqa: E402
import eval_board  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="models/boardnet")
    ap.add_argument("--size", type=int, default=512)
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--epochs", type=int, default=20)
    ap.add_argument("--epoch-size", type=int, default=8000, help="photos per epoch (sampled with replacement)")
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--strength", type=float, default=1.0, help="camera/colour augmentation strength")
    ap.add_argument("--val", type=int, default=150)
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--manifest", default="v1", choices=["v1", "v2"], help="v2 adds the oblique sessions (pack2)")
    ap.add_argument("--occlude", type=float, default=0.6, help="chance of painting synthetic hands/darts on a training photo")
    ap.add_argument("--new-weight", type=float, default=8.0, help="v2: sampling weight of each oblique-session photo (v1 photos = 1)")
    ap.add_argument("--resume", action="store_true")
    ap.add_argument("--smoke", action="store_true")
    ap.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    a = ap.parse_args()
    if a.smoke:
        a.size, a.batch, a.epochs, a.epoch_size, a.val, a.workers = 256, 4, 2, 16, 8, 0
    os.makedirs(a.out, exist_ok=True)

    if a.manifest == "v2":
        m = board_data.manifest_v2()
        train_items = m["train"] + m["new_train"]
        weights = [1.0] * len(m["train"]) + [a.new_weight] * len(m["new_train"])
        val_sets = {"holdout": m["val"][:a.val], "new": m["new_val"][:a.val]}
    else:
        m = board_data.manifest()
        train_items, weights = m["train"], None
        val_sets = {"holdout": m["val"][:a.val]}
    print("train photos %d, val sets %s, device %s" % (len(train_items), {k: len(v) for k, v in val_sets.items()}, a.device), flush=True)
    data = board_data.BoardData(train_items, a.size, True, a.strength, occlude=a.occlude)
    model = bm.BoardNet().to(a.device)
    opt = torch.optim.AdamW(model.parameters(), lr=a.lr, weight_decay=1e-4)
    steps = a.epochs * (a.epoch_size // a.batch)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=a.lr, total_steps=steps, pct_start=0.1)
    scaler = torch.amp.GradScaler(enabled=a.device == "cuda")
    start, best = 0, -1.0
    last = os.path.join(a.out, "board_last.pt")
    if a.resume and os.path.exists(last):
        ck = torch.load(last, map_location=a.device)
        model.load_state_dict(ck["model"])
        opt.load_state_dict(ck["opt"])
        sched.load_state_dict(ck["sched"])
        start, best = ck["epoch"], ck["best"]
        print("resumed at epoch", start, flush=True)

    for epoch in range(start, a.epochs):
        picks = random.Random(epoch).choices(range(len(data)), weights=weights, k=a.epoch_size)
        loader = DataLoader(Subset(data, picks), batch_size=a.batch, shuffle=True, num_workers=a.workers, drop_last=True,
                            persistent_workers=a.workers > 0)
        model.train()
        t0, run = time.time(), {}
        for step, b in enumerate(loader):
            x = b["image"].to(a.device)
            with torch.autocast(a.device, enabled=a.device == "cuda"):
                out = model(x)
            loss, parts = bm.board_loss(out.float(), b["mm"].to(a.device), b["valid"].to(a.device), b["cls"].to(a.device), b["heat"].to(a.device))
            opt.zero_grad(set_to_none=True)
            scaler.scale(loss).backward()
            scaler.step(opt)
            scaler.update()
            sched.step()
            for k, v in parts.items():
                run[k] = run.get(k, 0) + v
            if step % 50 == 0:
                print("  epoch %d step %d/%d loss %.3f %s" % (epoch + 1, step, len(loader), float(loss), json.dumps({k: round(v, 3) for k, v in parts.items()})), flush=True)
        n = max(1, len(loader))
        reports, scores = {}, []
        for name, items in val_sets.items():
            reports[name + "_plain"] = eval_board.evaluate(model, items, a.size, 0.0, a.device)
            reports[name + "_moved"] = eval_board.evaluate(model, items, a.size, a.strength, a.device)
            reports[name + "_hands"] = eval_board.evaluate(model, items, a.size, a.strength, a.device, occlude=1.0)
            scores += [reports[name + "_moved"]["section_geometry"], reports[name + "_hands"]["section_geometry"]]
        score = sum(scores) / len(scores)
        print("epoch %d/%d  %.0fs  train %s  score %.4f" % (epoch + 1, a.epochs, time.time() - t0, {k: round(v / n, 3) for k, v in run.items()}, score), flush=True)
        for k, v in reports.items():
            print("    %s %s" % (k, v), flush=True)
        if score > best:
            best = score
            torch.save({"model": model.state_dict(), "epoch": epoch + 1, "reports": reports}, os.path.join(a.out, "board_best.pt"))
        torch.save({"model": model.state_dict(), "opt": opt.state_dict(), "sched": sched.state_dict(), "epoch": epoch + 1, "best": best}, last)


if __name__ == "__main__":
    main()
