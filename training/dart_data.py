"""Dataset for DartNet: BoardNet's samples plus the dart tips.

Real tips come from the reviewed photos (models/dart_labels.json, or the .labels.json next to a local photo) and are moved with
the same random camera as the image. Synthetic darts painted by board_occlude add tips with a known flight axis.
Hands painted over the board never remove a label: a tip under a finger is still a dart the network has to find.
"""
import json
import os

import cv2
import numpy as np
import torch
from torch.utils.data import Dataset

import board_data
import board_labels as bl
import board_occlude
import dart_model as dm

_LABELS = None


def _labels():
    global _LABELS
    if _LABELS is None:
        pack = os.environ.get("BOARD_PACK")
        for p in ([os.path.join(pack, "dart_labels.json")] if pack else []) + [os.path.join(board_data.ROOT, "models", "dart_labels.json")]:
            if os.path.exists(p):
                with open(p, encoding="utf-8") as f:
                    _LABELS = json.load(f)
                break
        else:
            _LABELS = {}
    return _LABELS


def darts_for(photo):
    pack = os.environ.get("BOARD_PACK")
    if pack and os.path.abspath(photo).startswith(os.path.abspath(pack)):
        rel = os.path.relpath(photo, pack).replace("\\", "/")
        return _labels().get(rel, [])
    try:
        with open(photo[:-4] + ".labels.json", encoding="utf-8") as f:
            return json.load(f).get("darts") or []
    except (OSError, ValueError):
        return []


def make_sample(photo, corners, darts, size, rng, strength, occlude):
    h, w = photo.shape[:2]
    a = bl.letterbox_matrix(w, h, size)
    if rng is not None:
        a = bl.random_pose(rng, size, strength) @ a
    image = cv2.warpPerspective(photo, a, (size, size), flags=cv2.INTER_LINEAR, borderValue=(114, 114, 114))
    if rng is not None:
        image = bl.photometric(image, rng, strength)
    to_mm = bl.photo_to_mm_matrix(corners) @ np.linalg.inv(a)
    tips, axes = [], []
    if len(darts):
        p, _ = bl.apply(a, darts)
        tips += [tuple(q) for q in p]
        axes += [None] * len(p)
    if rng is not None and occlude > 0 and rng.random() < occlude:
        rec = []
        image = board_occlude.occlude(image, np.linalg.inv(to_mm), rng, records=rec)
        tips += [tuple(t) for t, _ in rec]
        axes += [ang for _, ang in rec]
    return image, bl.targets_for(to_mm, size), dm.tip_targets(tips, axes, size), to_mm, tips


class DartData(Dataset):
    def __init__(self, items, size=512, train=True, strength=1.0, seed=0, limit=None, occlude=0.0):
        self.items = items[:limit] if limit else items
        self.size, self.train, self.strength, self.seed, self.occlude = size, train, strength, seed, occlude

    def __len__(self):
        return len(self.items)

    def __getitem__(self, i):
        item = self.items[i]
        photo = cv2.imread(item["photo"], cv2.IMREAD_COLOR)
        corners = np.float32(item["corners"])
        rng = np.random.default_rng((self.seed, i, int.from_bytes(os.urandom(4), "little")) if self.train else (self.seed, i))
        image, t, d, to_mm, tips = make_sample(photo, corners, darts_for(item["photo"]), self.size, rng, self.strength, self.occlude)
        x = torch.from_numpy(cv2.cvtColor(image, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float() / 255
        pad = np.full((12, 2), -1e4, np.float32)  # true tips in input pixels, padded
        for k, tp in enumerate(tips[:12]):
            pad[k] = tp
        out = {"image": x, "mm": torch.from_numpy(t["mm"]), "valid": torch.from_numpy(t["valid"]), "cls": torch.from_numpy(t["cls"]),
               "heat": torch.from_numpy(t["heat"]), "index": i, "to_mm": torch.from_numpy(to_mm.astype(np.float32)),
               "tips_px": torch.from_numpy(pad)}
        for k, v in zip(("tip_heat", "tip_off", "tip_axis", "tip_om", "tip_am"), d):
            out[k] = torch.from_numpy(v)
        return out
