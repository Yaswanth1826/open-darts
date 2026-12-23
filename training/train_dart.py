"""Train DartNet (board + dart tips in one network), separate from train_board.py / train.py:

    python training/train_dart.py --out models/dartnet --init models/boardnet_gpu/board_best.pt --manifest v2 --epochs 30
    python training/train_dart.py --smoke

--init starts from BoardNet weights (the board part is already good); the board losses keep running so it does not forget the
board. The checkpoint with the best score (mean of board section accuracy and tip score_ok on moved-camera and hands validation)
is dart_best.pt; dart_last.pt is written every epoch and resumed with --resume.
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
import dart_data  # noqa: E402
import dart_model as dm  # noqa: E402
import eval_dart  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="models/dartnet")
    ap.add_argument("--init", help="BoardNet checkpoint (board_best.pt) to start from")
    ap.add_argument("--size", type=int, default=512)
    ap.add_argument("--batch", type=int, default=16)
    ap.add_argument("--epochs", type=int, default=30)
    ap.add_argument("--epoch-size", type=int, default=8000)
    ap.add_argument("--lr", type=float, default=1.5e-3)
    ap.add_argument("--strength", type=float, default=1.0)
    ap.add_argument("--val", type=int, default=120)
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--manifest", default="v2", choices=["v1", "v2"])
    ap.add_argument("--occlude", type=float, default=0.6)
    ap.add_argument("--new-weight", type=float, default=8.0)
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
    data = dart_data.DartData(train_items, a.size, True, a.strength, occlude=a.occlude)
    model = dm.DartNet().to(a.device)
    if a.init:
        model.load_board(torch.load(a.init, map_location=a.device)["model"])
        print("initialised from", a.init, flush=True)
    opt = torch.optim.AdamW(model.parameters(), lr=a.lr, weight_decay=1e-4)
    steps = a.epochs * (a.epoch_size // a.batch)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, max_lr=a.lr, total_steps=steps, pct_start=0.1)
    scaler = torch.amp.GradScaler(enabled=a.device == "cuda")
    start, best = 0, -1.0
    last = os.path.join(a.out, "dart_last.pt")
    if a.resume and os.path.exists(last):
        ck = torch.load(last, map_location=a.device)
        model.load_state_dict(ck["model"])
        opt.load_state_dict(ck["opt"])
        sched.load_state_dict(ck["sched"])
        start, best = ck["epoch"], ck["best"]
        print("resumed at epoch", start, flush=True)

    dev = a.device
    for epoch in range(start, a.epochs):
        picks = random.Random(epoch).choices(range(len(data)), weights=weights, k=a.epoch_size)
        loader = DataLoader(Subset(data, picks), batch_size=a.batch, shuffle=True, num_workers=a.workers, drop_last=True,
                            persistent_workers=a.workers > 0)
        model.train()
        t0, run = time.time(), {}
        for step, b in enumerate(loader):
            with torch.autocast(dev, enabled=dev == "cuda"):
                out = model(b["image"].to(dev))
            out = out.float()
            l1, p1 = bm.board_loss(out[:, :bm.OUT_CHANNELS], b["mm"].to(dev), b["valid"].to(dev), b["cls"].to(dev), b["heat"].to(dev))
            l2, p2 = dm.dart_loss(out, b["tip_heat"].to(dev), b["tip_off"].to(dev), b["tip_axis"].to(dev), b["tip_om"].to(dev), b["tip_am"].to(dev))
            loss = l1 + l2
            opt.zero_grad(set_to_none=True)
            scaler.scale(loss).backward()
            scaler.step(opt)
            scaler.update()
            sched.step()
            for k, v in {**p1, **p2}.items():
                run[k] = run.get(k, 0) + v
            if step % 50 == 0:
                print("  epoch %d step %d/%d loss %.3f" % (epoch + 1, step, len(loader), float(loss)), flush=True)
        n = max(1, len(loader))
        reports, scores = {}, []
        for name, items in val_sets.items():
            for tag, move, occ in (("moved", a.strength, 0.0), ("hands", a.strength, 1.0)):
                dd = eval_dart.evaluate(model, items, a.size, move, dev, occlude=occ)
                reports[name + "_" + tag] = dd
                scores.append(dd["score_ok"])
        score = sum(scores) / len(scores)
        print("epoch %d/%d  %.0fs  train %s  score %.4f" % (epoch + 1, a.epochs, time.time() - t0, {k: round(v / n, 3) for k, v in run.items()}, score), flush=True)
        for k, v in reports.items():
            print("    %s %s" % (k, v), flush=True)
        if score > best:
            best = score
            torch.save({"model": model.state_dict(), "epoch": epoch + 1, "reports": reports}, os.path.join(a.out, "dart_best.pt"))
        torch.save({"model": model.state_dict(), "opt": opt.state_dict(), "sched": sched.state_dict(), "epoch": epoch + 1, "best": best}, last)


if __name__ == "__main__":
    main()
