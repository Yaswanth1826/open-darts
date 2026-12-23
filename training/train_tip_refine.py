"""Trains the tip refiner: from a 96 px window of the photo (2.5 px per board mm) it says where the dart tip is, to a fraction of a mm.

    python train_tip_refine.py crops.npz --out tiprefine --epochs 30

Input  [1,3,96,96] RGB 0..1 (the window is axis aligned in the photo, scaled to 2.5 px/mm from the board homography).
Output [1,3]: dx, dy of the tip from the window centre in mm, and the logit that the window contains a tip.
The position is a soft-argmax over a 24 x 24 map, so it is translation equivariant and not limited to the cell grid.
"""
import argparse
import os

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

WIN = 96
PX_PER_MM = 2.5
MAX_SHIFT_PX = 20


def block(cin, cout, stride=1):
    return nn.Sequential(nn.Conv2d(cin, cout, 3, stride, 1, bias=False), nn.BatchNorm2d(cout), nn.ReLU(inplace=True))


class TipRefine(nn.Module):
    def __init__(self, w=32):
        super().__init__()
        self.stem = nn.Sequential(block(3, w, 2), block(w, w))  # 48
        self.s2 = nn.Sequential(block(w, 2 * w, 2), block(2 * w, 2 * w))  # 24
        self.ctx = nn.Sequential(block(2 * w, 4 * w, 2), block(4 * w, 4 * w), block(4 * w, 4 * w))  # 12, wide context
        self.up = nn.Conv2d(4 * w, 2 * w, 1)
        self.fuse = nn.Sequential(block(4 * w, 2 * w), block(2 * w, 2 * w))
        self.heat = nn.Conv2d(2 * w, 1, 1)
        self.pres = nn.Linear(4 * w, 1)
        xs = (torch.arange(24) + 0.5) * 4 - WIN / 2
        self.register_buffer("gx", (xs / PX_PER_MM)[None, :].expand(24, 24).reshape(-1))
        self.register_buffer("gy", (xs / PX_PER_MM)[:, None].expand(24, 24).reshape(-1))

    def forward(self, x):
        a = self.s2(self.stem(x))
        c = self.ctx(a)
        f = self.fuse(torch.cat([a, F.interpolate(self.up(c), size=a.shape[-2:], mode="nearest")], 1))
        p = F.softmax(self.heat(f).flatten(1), 1)
        px, py = (p * self.gx).sum(1), (p * self.gy).sum(1)
        return torch.stack([px, py, self.pres(c.mean((2, 3))).squeeze(1)], 1)


def windows(crops, positive, rng, train):
    """Random WIN windows out of the crops; returns images, target (dx, dy) in mm and presence."""
    n, c = len(crops), crops.shape[1]
    lo = (c - WIN) // 2
    out = np.empty((n, WIN, WIN, 3), np.uint8)
    tgt = np.zeros((n, 2), np.float32)
    for i in range(n):
        if positive:
            sx, sy = rng.integers(-MAX_SHIFT_PX, MAX_SHIFT_PX + 1, 2)
        else:
            sx, sy = rng.integers(-lo, lo + 1, 2)
        out[i] = crops[i, lo + sy:lo + sy + WIN, lo + sx:lo + sx + WIN]
        tgt[i] = (-sx / PX_PER_MM, -sy / PX_PER_MM)
    x = torch.from_numpy(out).permute(0, 3, 1, 2).float() / 255
    t = torch.from_numpy(tgt)
    if train:
        flip = torch.rand(n) < 0.5
        x[flip] = x[flip].flip(3)
        t[flip, 0] = -t[flip, 0]
        flip = torch.rand(n) < 0.5
        x[flip] = x[flip].flip(2)
        t[flip, 1] = -t[flip, 1]
        b = (torch.rand(n, 1, 1, 1) - 0.5) * 0.4
        k = 0.7 + torch.rand(n, 1, 1, 1) * 0.6
        g = 0.7 + torch.rand(n, 1, 1, 1) * 0.6
        col = 1 + (torch.rand(n, 3, 1, 1) - 0.5) * 0.2
        x = ((((x - 0.5) * k + 0.5 + b) * col).clamp(0, 1)) ** g
        x = (x + torch.randn_like(x) * 0.02 * torch.rand(n, 1, 1, 1)).clamp(0, 1)
    return x, t


def evaluate(model, d, rng, device):
    model.eval()
    with torch.no_grad():
        px, pt = windows(d["val_pos"], True, rng, False)
        pn, _ = windows(d["val_neg"], False, rng, False)
        op = torch.cat([model(px[i:i + 256].to(device)).cpu() for i in range(0, len(px), 256)])
        on = torch.cat([model(pn[i:i + 256].to(device)).cpu() for i in range(0, len(pn), 256)])
    err = (op[:, :2] - pt).norm(dim=1)
    base = pt.norm(dim=1)
    acc = ((op[:, 2] > 0).float().mean() + (on[:, 2] <= 0).float().mean()) / 2
    return {"median_mm": round(err.median().item(), 2), "p90_mm": round(err.quantile(0.9).item(), 2),
            "within_2mm": round((err < 2).float().mean().item(), 3), "no_refine_median_mm": round(base.median().item(), 2),
            "presence_acc": round(acc.item(), 3)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("crops")
    ap.add_argument("--out", default="tiprefine")
    ap.add_argument("--epochs", type=int, default=30)
    ap.add_argument("--batch", type=int, default=128)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--init", help="start from this checkpoint")
    ap.add_argument("--phone", help="npz of phone-photo crops to fine-tune on (and validate on)")
    ap.add_argument("--rep", type=int, default=25, help="times the phone positives are repeated per epoch")
    ap.add_argument("--base-n", type=int, default=3000, help="positives kept from the base crops when --phone is used")
    a = ap.parse_args()
    device = "cuda" if torch.cuda.is_available() else "cpu"
    d = {k: v for k, v in np.load(a.crops).items()}
    if a.phone:
        p = {k: v for k, v in np.load(a.phone).items()}
        d["train_pos"] = np.concatenate([d["train_pos"][:a.base_n]] + [p["train_pos"]] * a.rep)
        d["train_neg"] = np.concatenate([d["train_neg"][:a.base_n // 2]] + [p["train_neg"]] * (a.rep // 2))
        d["val_pos"], d["val_neg"] = p["val_pos"], p["val_neg"]
    rng = np.random.default_rng(0)
    model = TipRefine().to(device)
    if a.init:
        model.load_state_dict(torch.load(a.init, map_location=device)["model"])
    opt = torch.optim.AdamW(model.parameters(), a.lr, weight_decay=1e-4)
    steps = a.epochs * (len(d["train_pos"]) // a.batch)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, a.lr, total_steps=steps)
    os.makedirs(a.out, exist_ok=True)
    best = 1e9
    for ep in range(a.epochs):
        model.train()
        perm = rng.permutation(len(d["train_pos"]))
        nperm = rng.permutation(len(d["train_neg"]))
        tot = 0.0
        for s in range(len(d["train_pos"]) // a.batch):
            ip = perm[s * a.batch:(s + 1) * a.batch]
            inn = nperm[(s * a.batch) % len(nperm):][:a.batch // 2]
            xp, tp = windows(d["train_pos"][ip], True, rng, True)
            xn, _ = windows(d["train_neg"][inn], False, rng, True)
            x = torch.cat([xp, xn]).to(device)
            o = model(x)
            lp = F.smooth_l1_loss(o[:len(xp), :2], tp.to(device), beta=0.5)
            y = torch.cat([torch.ones(len(xp)), torch.zeros(len(xn))]).to(device)
            lc = F.binary_cross_entropy_with_logits(o[:, 2], y)
            loss = lp * 2 + lc
            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()
            tot += loss.item()
        r = evaluate(model, d, np.random.default_rng(5), device)
        print(f"epoch {ep + 1}/{a.epochs} loss {tot / max(s + 1, 1):.4f} {r}", flush=True)
        if r["median_mm"] < best:
            best = r["median_mm"]
            torch.save({"model": model.state_dict(), "val": r}, os.path.join(a.out, "tip_best.pt"))
    torch.save({"model": model.state_dict()}, os.path.join(a.out, "tip_last.pt"))


if __name__ == "__main__":
    main()
