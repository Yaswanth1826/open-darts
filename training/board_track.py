"""Temporal smoothing of the BoardNet calibration (the board does not move between frames; hands and darts do).

    tracker = BoardTracker(size=512)
    h = tracker.update(model_output)        # input pixel -> board mm homography, or None until a good fit exists

Per frame the network gives a fit and a quality (share of on-board cells that agree with the fit). The tracker
  * ignores frames with a poor fit (hand over the board, darts pulled, blur) and keeps the last good calibration,
  * low-pass filters good frames (the board's reference points in the image, weighted by quality), which removes jitter,
  * treats a large, persistent change as a real camera move: after `confirm` consecutive frames that agree with each other
    it jumps to the new pose (no slow drift through the wrong pose, and no jump on one bad frame).
    python training/board_track.py CHECKPOINT [--folder Screenshots/Training211226/Training] [--bad 0.3]
runs it offline on a time-ordered session with synthetic hands/darts painted into some frames and compares per-frame and tracked fits.
"""
import argparse
import os
import sys

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_labels as bl  # noqa: E402
import board_model as bm  # noqa: E402

RING = 150.0
REF_MM = np.float64([[0, 0]] + [[RING * np.cos(a), RING * np.sin(a)] for a in np.linspace(0, 2 * np.pi, 12, endpoint=False)])


def fit_quality(mm_map, cls_map, size, h, tol_mm=10.0):
    """Share of the on-board cells whose predicted mm position agrees with the homography h (input px -> mm)."""
    g = mm_map.shape[-1]
    ys, xs = np.nonzero(cls_map > 0)
    if len(xs) < 40 or h is None:
        return 0.0
    pts = np.stack([(xs + 0.5) * size / g, (ys + 0.5) * size / g], 1)
    pred, _ = bl.apply(h, pts)
    return float((np.hypot(*(pred - (mm_map[:, ys, xs].T * bl.MM_SCALE)).T) < tol_mm).mean())


def _ref_px(h):
    px, _ = bl.apply(np.linalg.inv(h), REF_MM)
    return px


def _h_from_px(px):
    h, _ = cv2.findHomography(px.astype(np.float32), REF_MM.astype(np.float32), 0)
    return h


class BoardTracker:
    def __init__(self, size=512, min_quality=0.5, alpha=0.25, accept_px=0.03, confirm=4):
        self.size, self.min_quality, self.alpha, self.accept, self.confirm = size, min_quality, alpha, accept_px, confirm
        self.px = None       # smoothed reference points in the image
        self.cand = []       # consecutive good frames that disagree with the current pose
        self.last_quality = 0.0
        self.state = "none"

    def _radius(self, px):
        return float(np.mean(np.hypot(*(px[1:] - px[0]).T))) or 1.0

    def update(self, out):
        mm_map, cls_map = bm.decode(out)
        h = bm.fit_homography(mm_map, cls_map, self.size)
        q = fit_quality(mm_map, cls_map, self.size, h)
        self.last_quality = q
        if h is None or q < self.min_quality:
            self.state = "held" if self.px is not None else "none"
            self.cand = []
            return self.current()
        px = _ref_px(h)
        if self.px is None:
            self.px, self.state = px, "init"
            return self.current()
        dev = float(np.mean(np.hypot(*(px - self.px).T))) / self._radius(self.px)
        if dev < self.accept:
            self.px = self.px + self.alpha * q * (px - self.px)
            self.cand, self.state = [], "tracking"
        else:
            if self.cand and float(np.mean(np.hypot(*(px - self.cand[-1]).T))) / self._radius(px) > self.accept:
                self.cand = []
            self.cand.append(px)
            if len(self.cand) >= self.confirm:
                self.px, self.cand, self.state = np.mean(self.cand, 0), [], "moved"
            else:
                self.state = "held"
        return self.current()

    def current(self):
        return None if self.px is None else _h_from_px(self.px)


def score(h, t, size=512):
    """Section accuracy of the homography h on the cells of the truth t (board_labels targets)."""
    import sections
    if h is None:
        return 0.0
    mm_true = t["mm"] * bl.MM_SCALE
    inside = t["valid"] & (np.hypot(mm_true[0], mm_true[1]) <= sections.BOARD_MM)
    ys, xs = np.nonzero(inside)
    g = mm_true.shape[-1]
    pred, _ = bl.apply(h, np.stack([(xs + 0.5) * size / g, (ys + 0.5) * size / g], 1))
    return float((sections.class_of_mm(pred[:, 0], pred[:, 1]) == t["cls"][ys, xs]).mean())


def main():
    import eval_board
    import board_occlude
    import torch
    ap = argparse.ArgumentParser()
    ap.add_argument("checkpoint")
    ap.add_argument("--folder", default=os.path.join(os.path.dirname(__file__), "..", "Screenshots", "Training211226", "Training"))
    ap.add_argument("--bad", type=float, default=0.3, help="share of frames that get hands/darts painted on")
    ap.add_argument("--max", type=int, default=150)
    ap.add_argument("--fixed", action="store_true", help="fixed camera: repeat 5 photos 30x each, only the painted hands/darts change")
    a = ap.parse_args()
    import board_data
    items = sorted(board_data.scan(a.folder), key=lambda e: os.path.basename(e["photo"]))[:a.max]
    if a.fixed:
        items = [e for e in items[::max(1, len(items) // 5)][:5] for _ in range(30)]
    model = eval_board.load(a.checkpoint).eval()
    rng = np.random.default_rng(1)
    tracker, raw, tr, states = BoardTracker(), [], [], []
    for i, e in enumerate(items):
        if a.fixed and i % 30 == 0:
            tracker = BoardTracker()
        photo = cv2.imread(e["photo"])
        corners = np.float32(e["corners"])
        image, t = bl.make_sample(photo, corners, 512)
        if rng.random() < a.bad:
            to_mm = bl.photo_to_mm_matrix(corners) @ np.linalg.inv(bl.letterbox_matrix(photo.shape[1], photo.shape[0], 512))
            image = board_occlude.occlude(image, np.linalg.inv(to_mm), rng)
        x = torch.from_numpy(cv2.cvtColor(image, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float()[None] / 255
        with torch.no_grad():
            out = model(x)[0].float()
        mm_map, cls_map = bm.decode(out)
        raw.append(score(bm.fit_homography(mm_map, cls_map, 512), t))
        tr.append(score(tracker.update(out), t))
        states.append(tracker.state)
        if os.environ.get("TRACK_DEBUG"):
            print(len(raw) - 1, "raw %.3f tracked %.3f q %.2f %s" % (raw[-1], tr[-1], tracker.last_quality, tracker.state))
    raw, tr = np.array(raw), np.array(tr)
    print("frames %d  per-frame: mean %.3f worst10%% %.3f  frames<0.9: %d" % (len(raw), raw.mean(), np.sort(raw)[:max(1, len(raw) // 10)].mean(), (raw < 0.9).sum()))
    print("tracked:           mean %.3f worst10%% %.3f  frames<0.9: %d   states %s" % (
        tr.mean(), np.sort(tr)[:max(1, len(tr) // 10)].mean(), (tr < 0.9).sum(), {s: states.count(s) for s in set(states)}))


if __name__ == "__main__":
    main()
