"""Direct per-dart score classifier: a board-aligned crop around a dart -> the score class (sections scheme), no mm regression.

The crop is cut around a rough tip position (jittered like DartNet's error, 3 mm) from a noisy board homography (like BoardNet's), 20-up,
at a fixed 2 px/mm. The network also gets the crop-centre board position (a calibration-free global hint). The loss is on the final score,
so errors near a wire are learnt as whatever the picture shows, not as a coordinate to be thresholded.

python train_dart_score.py OUT_DIR [--epochs 30] [--phone phone_items.json]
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

WIN, PXMM = 128, 2.0
JITTER_MM = 3.0


def crop_matrix(to_mm, centre, noise=None):
    """Photo -> crop matrix for a window of WIN px centred on `centre` (mm of the noisy frame)."""
    n = np.eye(3) if noise is None else noise
    t = np.array([[PXMM, 0, WIN / 2 - PXMM * centre[0]], [0, PXMM, WIN / 2 - PXMM * centre[1]], [0, 0, 1]])
    return t @ n @ to_mm


def random_noise(rng):
    a = np.radians(rng.normal(0, 0.4))
    s = 1 + rng.normal(0, 0.008)
    c, d = np.cos(a) * s, np.sin(a) * s
    return np.array([[c, -d, rng.normal(0, 1.0)], [d, c, rng.normal(0, 1.0)], [0, 0, 1]])


def cut(photo, to_mm, tip_mm, rng, train):
    noise = random_noise(rng) if train else np.eye(3)
    jit = rng.normal(0, JITTER_MM / 1.4, 2) if train else rng.uniform(-JITTER_MM, JITTER_MM, 2)
    centre = (noise @ np.array([tip_mm[0], tip_mm[1], 1.0]))[:2] + jit
    m = crop_matrix(to_mm, centre, noise)
    img = cv2.warpPerspective(photo, m, (WIN, WIN), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=(114, 114, 114))
    return img, centre


class Crops(Dataset):
    def __init__(self, items, train, length=None, weights=None):
        self.items = [it for it in items if "darts" in it or len(dart_data.darts_for(it["photo"]))]
        self.train, self.length = train, length or len(self.items)
        w = np.array([(weights or {}).get(it.get("src", "own"), 1.0) for it in self.items], float)
        self.p = w / w.sum()

    def __len__(self):
        return self.length

    def __getitem__(self, i):
        rng = np.random.default_rng() if self.train else np.random.default_rng(i)
        it = self.items[int(rng.choice(len(self.items), p=self.p)) if self.train else i % len(self.items)]
        photo = cv2.imread(it["photo"], cv2.IMREAD_COLOR)
        corners = np.float64(it["corners"])
        darts = np.float64(it["darts"] if "darts" in it else dart_data.darts_for(it["photo"]))
        if it.get("flat") and (not self.train or rng.random() < 0.85):
            photo, corners, darts = side_view(photo, corners, darts, rng)
        to_mm = bl.photo_to_mm_matrix(np.float32(corners)).astype(np.float64)
        tips = bl.apply(to_mm, darts)[0]
        k = int(rng.integers(len(tips)))
        if self.train and rng.random() < 0.5:
            photo, to_mm = flip_or_scale(photo, to_mm, rng)
        img, centre = cut(photo, to_mm, tips[k], rng, self.train)
        if self.train:
            img = bl.photometric(img, rng)
            if rng.random() < 0.3:
                img = occlude(img, rng)
        cls = int(sections.class_of_mm(*tips[k]))
        x = torch.from_numpy(img[:, :, ::-1].copy()).permute(2, 0, 1).float() / 255.0
        pos = torch.tensor([centre[0] / 170.0, centre[1] / 170.0, np.hypot(*centre) / 170.0], dtype=torch.float32)
        off = torch.tensor((tips[k] - centre) / JITTER_MM, dtype=torch.float32)
        return x, pos, cls, off


def side_view(photo, corners, darts, rng):
    """A flattened picture as a phone beside the board would see it (same generator as the YOLOX oblique copies)."""
    from oblique import oblique
    h, w = photo.shape[:2]
    rect = cv2.resize(photo, (640, 640), interpolation=cv2.INTER_AREA)
    frame = (960, 720) if rng.random() < 0.5 else (720, 960)
    yaw = rng.uniform(5, 65) * rng.choice([-1, 1])
    share = min(rng.uniform(0.4, 0.8) * (1.0 + 0.4 * abs(yaw) / 65), 0.9)
    img, m = oblique(rect, yaw, rng.uniform(-15, 20), rng.uniform(-5, 5), frame=frame, board_share=share,
                     shift=(rng.uniform(-0.08, 0.08), rng.uniform(-0.08, 0.08)), border=tuple(int(v) for v in rng.integers(20, 160, 3)))
    def mapped(p):
        return cv2.perspectiveTransform((np.float64(p) / [w, h])[None], m)[0]
    return img, mapped(corners), mapped(darts)


def flip_or_scale(photo, to_mm, rng):
    """Another resolution: photos come at all sizes."""
    s = float(rng.uniform(0.5, 1.0))
    small = cv2.resize(photo, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    return small, to_mm @ np.diag([1 / s, 1 / s, 1.0])


def occlude(img, rng):
    img = img.copy()
    for _ in range(int(rng.integers(1, 3))):
        w, h = int(rng.integers(10, 40)), int(rng.integers(10, 40))
        x, y = int(rng.integers(0, WIN - w)), int(rng.integers(0, WIN - h))
        if abs(x + w / 2 - WIN / 2) < 12 and abs(y + h / 2 - WIN / 2) < 12:
            continue
        img[y:y + h, x:x + w] = rng.integers(0, 255, 3)
    return img


def block(i, o, stride):
    return nn.Sequential(nn.Conv2d(i, o, 3, stride, 1, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True),
                         nn.Conv2d(o, o, 3, 1, 1, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True))


class ScoreNet(nn.Module):
    def __init__(self):
        super().__init__()
        self.body = nn.Sequential(block(3, 32, 2), block(32, 64, 2), block(64, 96, 2), block(96, 128, 2), block(128, 192, 2))
        self.pos = nn.Sequential(nn.Linear(3, 32), nn.ReLU(inplace=True))
        self.head = nn.Sequential(nn.Linear(192 * 2 + 32, 256), nn.ReLU(inplace=True), nn.Dropout(0.2))
        self.cls = nn.Linear(256, sections.NUM_CLASSES)
        self.off = nn.Linear(256, 2)

    def forward(self, x, pos):
        f = self.body((x - 0.5) / 0.25)
        f = torch.cat([f.mean((2, 3)), f.amax((2, 3)), self.pos(pos)], 1)
        h = self.head(f)
        return self.cls(h), self.off(h)


def evaluate(model, loader, dev):
    model.eval()
    ok = n = ok_cls = 0
    with torch.no_grad():
        for x, pos, cls, off in loader:
            lg, _ = model(x.to(dev), pos.to(dev))
            p = lg.argmax(1).cpu()
            ok += (p == cls).sum().item()
            n += len(cls)
    return ok / max(n, 1)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--epochs", type=int, default=30)
    ap.add_argument("--per-epoch", type=int, default=20000)
    ap.add_argument("--bs", type=int, default=128)
    ap.add_argument("--lr", type=float, default=2e-3)
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--phone", default=None, help="json list of {photo, corners, darts_px} extra items")
    ap.add_argument("--extra", default=None, help="json from build_extra_items.py (DeepDarts, DartScribe)")
    ap.add_argument("--w-own", type=float, default=1.0)
    ap.add_argument("--w-extra", type=float, default=1.0)
    ap.add_argument("--init", default=None)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    m = board_data.manifest_v2()
    tr = [it for k, v in m.items() if "val" not in k for it in v]
    va = [it for k, v in m.items() if "val" in k for it in v]
    dev = "cuda" if torch.cuda.is_available() else "cpu"
    vsets = {"own": Crops(va, False)}
    weights = {"own": a.w_own * 1.0}
    if a.extra:
        ex = json.load(open(a.extra))
        n_own = len(tr)
        for src in ("deepdarts", "dartscribe"):
            tr += [i for i in ex if i["src"] == src and i["split"] == "train"]
            te = [i for i in ex if i["src"] == src and i["split"] == "test"]
            rng0 = np.random.default_rng(0)
            te = [te[j] for j in rng0.permutation(len(te))[:600]]
            vsets[src] = Crops(te, False)
            n_src = sum(1 for i in tr if i.get("src") == src)
            weights[src] = a.w_extra * n_own / max(n_src, 1)
        weights["own"] = a.w_own
    tds = Crops(tr, True, a.per_epoch, weights)
    print("train photos", len(tds.items), "val", {k: len(v.items) for k, v in vsets.items()}, "weights", weights, flush=True)
    tl = DataLoader(tds, a.bs, num_workers=a.workers, drop_last=True, persistent_workers=True)
    vls = {k: DataLoader(v, 256, num_workers=a.workers) for k, v in vsets.items()}
    model = ScoreNet().to(dev)
    if a.init:
        model.load_state_dict(torch.load(a.init, map_location=dev))
    opt = torch.optim.AdamW(model.parameters(), a.lr, weight_decay=1e-4)
    steps = a.epochs * (a.per_epoch // a.bs)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, a.lr, total_steps=steps, pct_start=0.1)
    best = 0
    for ep in range(a.epochs):
        model.train()
        t0, tot = time.time(), 0.0
        for x, pos, cls, off in tl:
            x, pos, cls, off = x.to(dev), pos.to(dev), cls.to(dev), off.to(dev)
            lg, po = model(x, pos)
            loss = F.cross_entropy(lg, cls, label_smoothing=0.05) + 0.3 * F.smooth_l1_loss(po, off)
            opt.zero_grad()
            loss.backward()
            opt.step()
            sched.step()
            tot += loss.item()
        accs = {k: evaluate(model, v, dev) for k, v in vls.items()}
        acc = float(np.mean(list(accs.values())))
        print("ep %d loss %.3f val %s mean %.4f %.0fs" % (ep, tot / (a.per_epoch // a.bs), {k: round(v, 4) for k, v in accs.items()}, acc, time.time() - t0), flush=True)
        torch.save(model.state_dict(), os.path.join(a.out, "last.pt"))
        if acc > best:
            best = acc
            torch.save(model.state_dict(), os.path.join(a.out, "best.pt"))


if __name__ == "__main__":
    main()
