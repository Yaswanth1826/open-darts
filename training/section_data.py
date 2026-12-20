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
from oblique import oblique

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


def random_pose(rng):
    """A phone beside the board, as prepare_deepdarts.side_view draws it."""
    yaw = rng.uniform(5, 65) * rng.choice([-1, 1])
    return {"frame": (960, 720) if rng.rand() < 0.5 else (720, 960), "yaw": yaw, "pitch": rng.uniform(-15, 20), "roll": rng.uniform(-5, 5),
            "share": min(rng.uniform(0.4, 0.8) * (1.0 + 0.4 * abs(yaw) / 65), 0.9),
            "shift": (rng.uniform(-0.08, 0.08), rng.uniform(-0.08, 0.08)), "border": tuple(int(v) for v in rng.randint(20, 160, 3))}


def side_view(photo, corners, darts, pose):
    """A square-on DeepDarts picture as seen by a phone in `pose`: (frame, corners, darts) in frame pixels, or None if a corner is cut off."""
    size = photo.shape[1]
    frame, h = oblique(photo, pose["yaw"], pose["pitch"], pose["roll"], frame=pose["frame"], board_share=pose["share"], shift=pose["shift"], border=pose["border"])
    move = lambda pts: cv2.perspectiveTransform(np.float64(pts)[None] / size, h)[0] if len(pts) else np.zeros((0, 2))
    corners, darts = move(corners), move(darts)
    fw, fh = pose["frame"]
    margin = 12
    if (corners < margin).any() or (corners[:, 0] > fw - margin).any() or (corners[:, 1] > fh - margin).any():
        return None
    return frame, corners.astype(np.float32), darts


class PairDataset(Dataset):
    def __init__(self, manifest, root=".", size=384, train=True, jitter_mm=2.0, seed=0, limit=None, oblique_rate=0.8, moved_rate=0.3, empty_rate=0.0):
        self.samples = [json.loads(line) for line in open(manifest)]
        if limit:
            step = max(1, len(self.samples) // limit)
            self.samples = self.samples[::step][:limit]
        self.roots = root.split(",")  # photos may live in several folders (several Kaggle datasets)
        self.size, self.train, self.jitter_mm, self.seed, self.empty_rate = size, train, jitter_mm, seed, empty_rate
        self.oblique_rate, self.moved_rate = oblique_rate, moved_rate  # DeepDarts pictures: share seen from the side, share where the camera moved between the two
        self.out = size // 2

    def __len__(self):
        return len(self.samples)

    def read(self, path):
        for root in self.roots:
            full = os.path.join(root, path.replace("\\", "/"))
            if os.path.isfile(full):  # cv2 warns loudly on every miss, so only open files that exist
                img = cv2.imread(full, cv2.IMREAD_COLOR)
                if img is not None:
                    return img
        raise FileNotFoundError(path)

    def sampling_weights(self, own=3.0, bull=4.0, double=2.0):
        """Per-sample weights for a WeightedRandomSampler: own photos count more than the public ones (they are the camera
        and board the app meets), and throws into the bulls (very few) and the doubles count more again."""
        weights = []
        for s in self.samples:
            w = own if "Screenshots" in s["after"]["photo"] else 1.0
            names = s.get("new_scores", [])
            if any(n in ("SB", "DB") for n in names):
                w *= bull
            elif any(n.startswith("D") for n in names):
                w *= double
            weights.append(w)
        return weights

    def side(self, side, pose):
        photo, corners, darts = self.read(side["photo"]), np.float32(side["corners"]), np.float64(side["darts"]).reshape(-1, 2)
        if pose is not None:
            seen = side_view(photo, corners, darts, pose)
            if seen is not None:
                return seen
        return photo, corners, darts

    def __getitem__(self, index):
        s = self.samples[index]
        rng = np.random.RandomState(None if self.train else self.seed * 100003 + index)
        if self.train and self.empty_rate and s["kind"] != "same" and rng.rand() < self.empty_rate:
            s = dict(s, kind="same", new=[], new_scores=[], moved_px=0.0)  # nothing was thrown: teaches the model not to invent darts
        size, out = self.size, self.out
        gain = rng.uniform(0.75, 1.25) if self.train else 1.0
        bias = rng.uniform(-0.08, 0.08) if self.train else 0.0
        pose_before = pose_after = None
        if s.get("synthetic") and rng.rand() < self.oblique_rate:
            pose_after = random_pose(rng)
            pose_before = random_pose(rng) if rng.rand() < self.moved_rate and s["kind"] != "same" else pose_after
        views, tips_view = [], None
        for key, pose in (("before", pose_before), ("after", pose_after)):
            side = s["after"] if key == "before" and s["kind"] == "same" else s[key]
            photo, true, darts = self.side(side, pose)
            est = drifted(true, size, self.jitter_mm, rng) if self.jitter_mm > 0 else true
            view, h = sections.flatten(photo, est, size)
            view = cv2.cvtColor(view, cv2.COLOR_BGR2RGB)
            views.append(photometric(view, rng, gain, bias) if self.train else view.astype(np.float32) / 255.0)
            if key == "after":
                classes = sections.section_map(est, true, size, out)
                tips_view = sections.to_view(darts, h)
                true_mm = sections.to_mm(darts, true, size)
        ring, sector = ring_and_sector(classes)
        cells = tips_view * out / size
        new = [cells[i] for i in s["new"]]
        heat = np.stack([gaussian_heat(new, out), gaussian_heat(list(cells), out)])
        offset = np.zeros((2, out, out), np.float32)  # where the tip is inside its cell, set on the tip cell only
        for cx, cy in new:
            if 0 <= int(cx) < out and 0 <= int(cy) < out:
                offset[:, int(cy), int(cx)] = (cx - int(cx) - 0.5, cy - int(cy) - 0.5)
        heat = np.concatenate([heat, offset])
        x = np.concatenate(views, -1).transpose(2, 0, 1)
        meta = {"index": index, "kind": s["kind"], "new": [list(map(float, cells[i])) for i in s["new"]],
                "new_truth": [sections.score_of(*true_mm[i]) for i in s["new"]],
                "present": [list(map(float, c)) for c in cells], "moved_px": s["moved_px"]}
        return (torch.from_numpy(np.ascontiguousarray(x)), torch.from_numpy(ring), torch.from_numpy(sector),
                torch.from_numpy(heat)), meta


def collate(batch):
    xs, metas = zip(*batch)
    return tuple(torch.stack(t) for t in zip(*xs)), list(metas)
