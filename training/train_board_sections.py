"""Whole-board section-presence model: no tip coordinate anywhere in the decision.

The photo is rectified to a canonical board (20 up, 1.067 px/mm, 384 px) with a NOISY homography (BoardNet-like error), and the
network outputs, for each of the 82 scoring sections (DB, SB, and S/D/T x 20), whether a dart tip is in it and how many. Features are
pooled inside each section's fixed mask of the canonical board, so the decision is "what does this section look like", with the
whole board's context (barrels, flights, hands, shadows, wires, colours) in the receptive field. Empty boards are real training
samples (all-zero targets), so flights/shadows alone must not switch a section on.
A tip heat map (stride 4) is trained as an auxiliary signal only; it is not used to decide the score.
New dart = a section whose count went up since the previous look.

python train_board_sections.py OUT_DIR [--extra extra_items.json] [--epochs 30]
"""
import argparse
import json
import os
import time

import cv2
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
from torch.utils.data import DataLoader, Dataset

import board_data
import board_labels as bl
import dart_data
import sections
import train_dart_score as tds

RES = 384
SC = RES / 360.0
K = 82  # sections: class 1..82 of sections.class_of_mm (miss = 0 is not a section)
HEAT = RES // 4
MAXN = 3.0
R_MM = np.array([[SC, 0, RES / 2], [0, SC, RES / 2], [0, 0, 1.0]])


def set_res(res):
    """Switch the canonical board size (must run before the model and datasets are built; dataloader workers fork afterwards)."""
    global RES, SC, HEAT, R_MM
    RES = res
    SC = RES / 360.0
    HEAT = RES // 4
    R_MM = np.array([[SC, 0, RES / 2], [0, SC, RES / 2], [0, 0, 1.0]])


def noise_matrix(rng, strength=1.0):
    a = np.radians(rng.normal(0, 0.5 * strength))
    s = 1 + rng.normal(0, 0.01 * strength)
    c, d = np.cos(a) * s, np.sin(a) * s
    p = rng.normal(0, 3e-5 * strength, 2)
    return np.array([[c, -d, rng.normal(0, 1.5 * strength)], [d, c, rng.normal(0, 1.5 * strength)], [p[0], p[1], 1.0]])


def heat_target(pts_rect):
    yy, xx = np.mgrid[0:HEAT, 0:HEAT].astype(np.float32)
    h = np.zeros((HEAT, HEAT), np.float32)
    for x, y in pts_rect:
        gx, gy = x / 4.0, y / 4.0
        h = np.maximum(h, np.exp(-((xx - gx) ** 2 + (yy - gy) ** 2) / (2 * 1.2 ** 2)))
    return h


class Boards(Dataset):
    def __init__(self, items, train, length=None, weights=None, boost=None):
        self.items, self.train = items, train
        self.res = RES  # spawned workers (Windows) re-import the module with the default size
        self.length = length or len(items)
        w = np.array([(weights or {}).get(it.get("src", "own"), 1.0) for it in items], float)
        if boost:  # extra sampling weight for hard buckets, e.g. {"multi_close": 3}
            import bsec_buckets
            w *= np.array([boost.get(bsec_buckets.item_bucket(it), 1.0) for it in items])
        self.p = w / w.sum()

    def __len__(self):
        return self.length

    def __getitem__(self, i):
        if RES != self.res:
            set_res(self.res)
        rng = np.random.default_rng() if self.train else np.random.default_rng(i)
        it = self.items[int(rng.choice(len(self.items), p=self.p)) if self.train else i % len(self.items)]
        photo = cv2.imread(it["photo"], cv2.IMREAD_COLOR)
        corners = np.float64(it["corners"])
        darts = np.float64(it["darts"] if "darts" in it else dart_data.darts_for(it["photo"])).reshape(-1, 2)
        if it.get("flat") and (not self.train or rng.random() < 0.85):
            photo, corners, darts = tds.side_view(photo, corners, darts, rng)
        to_mm = bl.photo_to_mm_matrix(np.float32(corners)).astype(np.float64)
        tips = bl.apply(to_mm, darts)[0] if len(darts) else np.zeros((0, 2))
        if self.train and rng.random() < 0.5:
            photo, to_mm = tds.flip_or_scale(photo, to_mm, rng)
        n = noise_matrix(rng) if self.train else np.eye(3)
        m = R_MM @ n @ to_mm
        img = cv2.warpPerspective(photo, m, (RES, RES), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=(114, 114, 114))
        if self.train:
            img = bl.photometric(img, rng)
            for _ in range(int(rng.integers(0, 3)) if rng.random() < 0.4 else 0):
                w, h = int(rng.integers(20, 90)), int(rng.integers(20, 90))
                x, y = int(rng.integers(0, RES - w)), int(rng.integers(0, RES - h))
                img[y:y + h, x:x + w] = rng.integers(0, 255, 3)
        pres = np.zeros(K, np.float32)
        cnt = np.zeros(K, np.float32)
        rect_pts = []
        for p in tips:
            c = int(sections.class_of_mm(*p))
            if c == 0:
                continue
            pres[c - 1] = 1
            cnt[c - 1] += 1
            q = (R_MM @ n @ np.array([p[0], p[1], 1.0]))
            rect_pts.append(q[:2] / q[2])
        x = torch.from_numpy(img[:, :, ::-1].copy()).permute(2, 0, 1).float() / 255.0
        return x, torch.from_numpy(pres), torch.from_numpy(np.minimum(cnt, MAXN)), torch.from_numpy(heat_target(rect_pts))


def section_masks(stride=4):
    n = RES // stride
    ys, xs = np.mgrid[0:n, 0:n]
    mm_x = (xs * stride + stride / 2 - RES / 2) / SC
    mm_y = (ys * stride + stride / 2 - RES / 2) / SC
    cls = sections.class_of_mm(mm_x, mm_y)
    m = np.zeros((K, n, n), np.float32)
    for k in range(K):
        m[k] = (cls == k + 1)
    t = torch.from_numpy(m)[None]
    t = F.max_pool2d(t, 3, 1, 1)[0]  # one cell of slack: a tip on a wire belongs to both sides' features
    return t.reshape(K, -1)


def block(i, o, stride):
    return nn.Sequential(nn.Conv2d(i, o, 3, stride, 1, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True),
                         nn.Conv2d(o, o, 3, 1, 1, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True))


class BoardSections(nn.Module):
    def __init__(self, c=64):
        super().__init__()
        self.stem = nn.Sequential(nn.Conv2d(5, 32, 3, 2, 1, bias=False), nn.BatchNorm2d(32), nn.ReLU(inplace=True))  # /2
        self.b4 = block(32, 48, 2)    # /4
        self.b8 = block(48, 96, 2)    # /8
        self.b16 = block(96, 128, 2)  # /16
        self.b32 = nn.Sequential(block(128, 192, 2), nn.Conv2d(192, 192, 3, 1, 2, dilation=2), nn.ReLU(inplace=True))  # /32
        self.l16, self.l8, self.l4 = nn.Conv2d(128, c, 1), nn.Conv2d(96, c, 1), nn.Conv2d(48, c, 1)
        self.l32 = nn.Conv2d(192, c, 1)
        self.smooth = nn.Sequential(nn.Conv2d(c, c, 3, 1, 1, bias=False), nn.BatchNorm2d(c), nn.ReLU(inplace=True))
        self.heat = nn.Conv2d(c, 1, 1)
        self.emb = nn.Embedding(K, 16)
        self.mlp = nn.Sequential(nn.Linear(2 * c + 16, 128), nn.ReLU(inplace=True), nn.Linear(128, 2))
        self.register_buffer("masks", section_masks(4))
        self.register_buffer("area", self.masks.sum(1).clamp(min=1))
        ys, xs = torch.meshgrid(torch.linspace(-1, 1, RES), torch.linspace(-1, 1, RES), indexing="ij")
        self.register_buffer("coord", torch.stack([xs, ys])[None])

    def forward(self, x):
        x = torch.cat([(x - 0.5) / 0.25, self.coord.expand(len(x), -1, -1, -1)], 1)
        f2 = self.stem(x)
        f4 = self.b4(f2)
        f8 = self.b8(f4)
        f16 = self.b16(f8)
        f32 = self.b32(f16)
        p = self.l32(f32)
        p = self.l16(f16) + F.interpolate(p, scale_factor=2, mode="nearest")
        p = self.l8(f8) + F.interpolate(p, scale_factor=2, mode="nearest")
        p = self.l4(f4) + F.interpolate(p, scale_factor=2, mode="nearest")
        p = self.smooth(p)
        heat = self.heat(p)[:, 0]
        flat = p.flatten(2)  # B, C, HW
        mean = torch.einsum("bcn,kn->bkc", flat, self.masks) / self.area[None, :, None]
        sq = torch.einsum("bcn,kn->bkc", flat * flat, self.masks) / self.area[None, :, None]
        e = self.emb.weight[None].expand(len(x), -1, -1)
        out = self.mlp(torch.cat([mean, sq, e], 2))
        return out[..., 0], out[..., 1], heat


def evaluate(model, loader, dev):
    model.eval()
    tp = pp = tt = exact = n = empty = empty_fp = 0
    with torch.no_grad():
        for x, pres, cnt, _ in loader:
            lp, lc, _ = model(x.to(dev))
            pred = (lp.sigmoid() > 0.5).cpu()
            truth = pres > 0.5
            tp += (pred & truth).sum().item()
            pp += pred.sum().item()
            tt += truth.sum().item()
            exact += (pred == truth).all(1).sum().item()
            none = truth.sum(1) == 0
            empty += none.sum().item()
            empty_fp += (pred.sum(1)[none] > 0).sum().item()
            n += len(x)
    prec, rec = tp / max(pp, 1), tp / max(tt, 1)
    return {"exact": round(exact / n, 4), "prec": round(prec, 4), "rec": round(rec, 4), "empty_fp": round(empty_fp / max(empty, 1), 4)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--epochs", type=int, default=30)
    ap.add_argument("--per-epoch", type=int, default=16000)
    ap.add_argument("--bs", type=int, default=32)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--extra", default=None)
    ap.add_argument("--init", default=None)
    ap.add_argument("--val-n", type=int, default=400)
    ap.add_argument("--res", type=int, default=RES, help="canonical board size in px (multiple of 32); the exporter needs the same value")
    ap.add_argument("--count-w", type=float, default=0.3, help="weight of the per-section count loss")
    ap.add_argument("--pos-w", type=float, default=1.5, help="positive weight of the section-presence loss")
    ap.add_argument("--boost", default="", help="bucket sampling boosts, e.g. multi_close=3,same_section=3,multi_apart=1.5")
    a = ap.parse_args()
    set_res(a.res)
    boost = {k: float(v) for k, v in (p.split("=") for p in a.boost.split(",") if p)}
    os.makedirs(a.out, exist_ok=True)
    m = board_data.manifest_v2()
    tr = [dict(it, src="own") for k, v in m.items() if "val" not in k for it in v]
    va = [dict(it, src="own") for k, v in m.items() if "val" in k for it in v]
    dev = "cuda" if torch.cuda.is_available() else "cpu"
    vsets = {"own": Boards(va, False)}
    weights = {"own": 1.0}
    n_own = len(tr)
    if a.extra:
        ex = json.load(open(a.extra))
        for src in ("deepdarts", "dartscribe"):
            s_tr = [i for i in ex if i["src"] == src and i["split"] == "train"]
            te = [i for i in ex if i["src"] == src and i["split"] == "test"]
            te = [te[j] for j in np.random.default_rng(0).permutation(len(te))[:a.val_n]]
            tr += s_tr
            vsets[src] = Boards(te, False)
            weights[src] = n_own / max(len(s_tr), 1) * (2.5 if src == "dartscribe" else 1.0)
    tds_ = Boards(tr, True, a.per_epoch, weights, boost)
    print("train", len(tr), "val", {k: len(v.items) for k, v in vsets.items()}, "weights", weights, flush=True)
    tl = DataLoader(tds_, a.bs, num_workers=a.workers, drop_last=True, persistent_workers=True)
    vls = {k: DataLoader(v, 64, num_workers=a.workers) for k, v in vsets.items()}
    model = BoardSections().to(dev)
    if a.init:
        model.load_state_dict(torch.load(a.init, map_location=dev))
    opt = torch.optim.AdamW(model.parameters(), a.lr, weight_decay=1e-4)
    spe = a.per_epoch // a.bs
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, a.lr, total_steps=a.epochs * spe, pct_start=0.1)
    best = 0
    for ep in range(a.epochs):
        model.train()
        t0, tot = time.time(), 0.0
        for x, pres, cnt, heat in tl:
            x, pres, cnt, heat = x.to(dev), pres.to(dev), cnt.to(dev), heat.to(dev)
            lp, lc, lh = model(x)
            pw = torch.tensor(a.pos_w, device=dev)
            loss = F.binary_cross_entropy_with_logits(lp, pres, pos_weight=pw, reduction="sum") / len(x)
            loss = loss + F.smooth_l1_loss(lc, cnt, reduction="sum") / len(x) * a.count_w
            loss = loss + 0.5 * F.binary_cross_entropy_with_logits(lh, heat, pos_weight=torch.tensor(20.0, device=dev), reduction="mean") * 10
            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()
            tot += loss.item()
        res = {k: evaluate(model, v, dev) for k, v in vls.items()}
        score = float(np.mean([r["exact"] for r in res.values()]))
        print("ep %d loss %.3f %s mean_exact %.4f %.0fs" % (ep, tot / spe, json.dumps(res), score, time.time() - t0), flush=True)
        torch.save(model.state_dict(), os.path.join(a.out, "last.pt"))
        if score > best:
            best = score
            torch.save(model.state_dict(), os.path.join(a.out, "best.pt"))


if __name__ == "__main__":
    main()
