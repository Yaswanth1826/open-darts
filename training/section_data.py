"""Training data for SectionNet: renders a before/after pair from build_pairs.py's manifest on the fly.

The input views are made with *estimated* corners (the true corners plus a random drift of a few mm, as a real lock has),
the labels are read through the *true* corners. Before and after drift independently, so the model also learns to cope with
a reference that is not perfectly registered.
"""
import json
import os

import cv2
import numpy as np
import torch
from torch.utils.data import Dataset

import sections

IGNORE = -100


def ring_and_sector(classes):
    """Model targets from section classes: ring 0..6 and sector 0..19 (IGNORE where the sector does not apply)."""
    ring = np.where(classes < 3, classes, 3 + (classes - 3) % 4)
    sector = np.where(classes >= 3, (classes - 3) // 4, IGNORE)
    return ring.astype(np.int64), sector.astype(np.int64)


def drifted(true_corners, size, sigma_mm, rng):
    """Corners as a lock that is off by about sigma_mm on the board would place them (photo pixels)."""
    h = sections.to_view_matrix(true_corners, size)
    nominal = sections.nominal_corners(size).astype(np.float64)
    scale = sections.px_per_mm(size)
    sigma = sigma_mm * (3.0 if rng.rand() < 0.15 else 1.0)  # now and then a bad lock
    shift = rng.normal(0, sigma * 0.7, 2)
    delta = (rng.normal(0, sigma, (4, 2)) + shift) * scale
    back = np.linalg.inv(h)
    return cv2.perspectiveTransform((nominal + delta)[None], back)[0].astype(np.float32)


def gaussian_heat(points, size, sigma_mm=3.0):
    """Heat at output-cell coordinates `points`, exactly 1 on the cell holding the point."""
    heat = sections.heatmap(points, size, sigma_mm)  # the output grid is itself a view of that size
    for x, y in points:
        if 0 <= int(x) < size and 0 <= int(y) < size:
            heat[int(y), int(x)] = 1.0
    return heat


def photometric(img, rng, gain, bias):
    img = img.astype(np.float32) / 255.0
    img = img * (gain * rng.uniform(0.97, 1.03)) + bias + rng.normal(0, 0.01)
    return np.clip(img, 0, 1)


class PairDataset(Dataset):
    def __init__(self, manifest, root=".", size=384, train=True, jitter_mm=2.0, seed=0, limit=None):
        self.samples = [json.loads(line) for line in open(manifest)]
        if limit:
            step = max(1, len(self.samples) // limit)
            self.samples = self.samples[::step][:limit]
        self.root, self.size, self.train, self.jitter_mm, self.seed = root, size, train, jitter_mm, seed
        self.out = size // 2

    def __len__(self):
        return len(self.samples)

    def read(self, path):
        img = cv2.imread(os.path.join(self.root, path.replace("\\", "/")), cv2.IMREAD_COLOR)
        if img is None:
            raise FileNotFoundError(path)
        return img

    def __getitem__(self, index):
        s = self.samples[index]
        rng = np.random.RandomState(None if self.train else self.seed * 100003 + index)
        size, out = self.size, self.out
        gain = rng.uniform(0.75, 1.25) if self.train else 1.0
        bias = rng.uniform(-0.08, 0.08) if self.train else 0.0
        views, tips_view = [], None
        for key in ("before", "after"):
            side = s[key]
            if key == "before" and s["kind"] == "same":
                side = s["after"]
            true = np.float32(side["corners"])
            est = drifted(true, size, self.jitter_mm, rng) if self.jitter_mm > 0 else true
            photo = self.read(side["photo"])
            view, h = sections.flatten(photo, est, size)
            view = cv2.cvtColor(view, cv2.COLOR_BGR2RGB)
            views.append(photometric(view, rng, gain, bias) if self.train else view.astype(np.float32) / 255.0)
            if key == "after":
                classes = sections.section_map(est, true, size, out)
                tips_view = sections.to_view(side["darts"], h)
                true_mm = sections.to_mm(side["darts"], true, size)
        ring, sector = ring_and_sector(classes)
        cells = tips_view * out / size
        new = [cells[i] for i in s["new"]]
        heat = np.stack([gaussian_heat(new, out), gaussian_heat(list(cells), out)])
        x = np.concatenate(views, -1).transpose(2, 0, 1)
        meta = {"index": index, "kind": s["kind"], "new": [list(map(float, cells[i])) for i in s["new"]],
                "new_truth": [sections.score_of(*true_mm[i]) for i in s["new"]],
                "present": [list(map(float, c)) for c in cells], "moved_px": s["moved_px"]}
        return (torch.from_numpy(np.ascontiguousarray(x)), torch.from_numpy(ring), torch.from_numpy(sector),
                torch.from_numpy(heat)), meta


def collate(batch):
    xs, metas = zip(*batch)
    return tuple(torch.stack(t) for t in zip(*xs)), list(metas)
