"""Stress-test one detector with progressively less contact evidence on reviewed validation pairs.

The previous dart positions and the board transform are supplied from labels. We take
the strongest mark beyond 5 mm of every previous dart. Close pairs can be suppressed.
This measures sensitivity to synthetic occlusion, not live scoring or real tip lengths.
"""
import argparse
from collections import Counter
import math
from pathlib import Path
import zipfile

import cv2
import numpy as np

from contact_pairs import SCALE, label_points, pairs
import eval_real as ev

RADII = (0, 5, 10, 16)  # pixels at 640
THRESHOLDS = (ev.DART_SCORE, ev.WEAK_MIN)


def obscure_contact(before, current, point, radius):
    if not radius:
        return current
    mask = np.zeros(current.shape[:2], np.uint8)
    center = tuple(np.round(ev.SIZE * (.5 + np.array(point) * SCALE)).astype(int))
    cv2.circle(mask, center, radius, 1, -1)
    result = current.copy()
    result[mask > 0] = before[mask > 0]
    return result


def detect(net, image):
    return [(s, (x - ev.SIZE / 2) / ev.MM_TO_FLAT, (y - ev.SIZE / 2) / ev.MM_TO_FLAT)
            for c, s, x, y in net.run(image, min_score=min(THRESHOLDS)) if c == 0]


def observations(net, archive):
    def read(name):
        buf = np.frombuffer(archive.read(name), np.uint8)
        bgr = cv2.imdecode(buf, cv2.IMREAD_COLOR)
        if bgr is None or bgr.shape[:2] != (ev.SIZE, ev.SIZE):
            raise ValueError(f"Expected a {ev.SIZE} square flat view for {name}")
        return cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)

    for ref, name, _, point in pairs(archive, "val"):
        old = label_points(archive, ref)
        before, current = read(ref), read(name)
        for radius in RADII if point is not None else (0,):
            image = obscure_contact(before, current, point, radius)
            yield point, old, radius, detect(net, image)


def summarize(rows, threshold):
    counts = {r: Counter() for r in RADII}
    distances = {r: [] for r in RADII}
    false, negatives = 0, 0
    for point, old, radius, marks in rows:
        tip = max((m for m in marks if m[0] >= threshold and
                   all(math.dist(m[1:], p) > 5 for p in old)), default=None)
        if point is None:
            negatives += 1
            false += tip is not None
        elif tip is None:
            counts[radius]["missed"] += 1
        else:
            distances[radius].append(math.dist(tip[1:], point))
            correct = ev.score_of(*tip[1:]) == ev.score_of(*point)
            counts[radius]["correct" if correct else "wrong"] += 1
            if not correct and tip[0] >= .75:
                counts[radius]["wrong_at_0.75_or_above"] += 1
    return counts, distances, false, negatives


def report(rows, threshold):
    counts, distances, false, negatives = summarize(rows, threshold)
    print(f"Threshold {threshold}, false arrivals on unchanged or retrieval pairs {false}/{negatives}")
    for radius in RADII:
        errors = distances[radius]
        median = round(float(np.median(errors)), 2) if errors else None
        print(f"Mask radius {radius} px, {dict(counts[radius])}, median detected error {median} mm")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, default=Path("training/my_photos_all.zip"))
    parser.add_argument("--model", type=Path, default=Path("app/src/debug/assets/dartnet_personal.tflite"))
    args = parser.parse_args()
    cv2.setNumThreads(1)
    ev.WEAK = True  # Use the same suppression distance for both confidence thresholds.
    with zipfile.ZipFile(args.archive) as source:
        rows = list(observations(ev.Net(str(args.model)), source))
    if not rows:
        parser.error("No validation pairs")
    for threshold in THRESHOLDS:
        report(rows, threshold)
