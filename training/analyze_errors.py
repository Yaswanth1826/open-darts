"""Breaks down where the shipped model's score errors come from, on labelled photos (default: Screenshots\\Holdout).

    python analyze_errors.py ..\\Screenshots\\Holdout [--model ..\\app\\src\\main\\assets\\dartnet.tflite] [--cold] [--csv errors.csv]

Uses the same detection as eval_real.py (with weak marks and the barrel filter, the board known from the labelled corners unless --cold).
For every dart it reports whether it was found, whether the score was right, and how far the true tip lies from the nearest scoring
boundary (a ring or a wire). It answers: are the wrong scores mostly tips that sit within a millimetre or two of a line, or gross misses?
"""
import argparse
import csv
import json
import math
import os
from collections import Counter

import cv2
import numpy as np

import eval_real as ev
from from_captures import labels_path, photos_in

RINGS = (6.35, 15.9, 97.0, 105.0, 162.0, 170.0)


def boundary_distance(x, y):
    """Millimetres from (x, y) to the nearest ring or wire of the scoring area it is in (the bull has no wires)."""
    r = math.hypot(x, y)
    nearest = min(abs(r - ring) for ring in RINGS)
    if 15.9 < r < 170:
        angle = (math.degrees(math.atan2(x, -y)) + 9) % 18  # 0..18 inside a segment
        nearest = min(nearest, r * math.sin(math.radians(min(angle, 18 - angle))))
    return nearest


def split(score):
    """'T20' -> ('T', 20); 'DB' -> ('DB', 25); 'miss' -> ('miss', 0)."""
    if score in ("DB", "SB"):
        return score, 25
    if score == "miss":
        return "miss", 0
    return score[0], int(score[1:])


def kind(truth, found):
    ring_t, number_t = split(truth)
    ring_f, number_f = split(found)
    if ring_t == ring_f:
        return "number only (wire)"
    if number_t == number_f:
        return "ring only (%s>%s)" % (ring_t, ring_f)
    return "ring and number"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folder")
    parser.add_argument("--model", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "dartnet.tflite"))
    parser.add_argument("--cold", action="store_true")
    parser.add_argument("--csv", default=None)
    args = parser.parse_args()
    ev.WEAK = True
    net = ev.Net(args.model)

    rows = []
    missed_rows = []
    extra = 0
    photos = 0
    for photo in photos_in(args.folder):
        if not os.path.exists(labels_path(photo)):
            continue
        label = json.load(open(labels_path(photo)))
        if label.get("skip") or len(label.get("corners", [])) != 4:
            continue
        bgr = cv2.imread(photo)
        if bgr is None:
            continue
        photos += 1
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        height, width = rgb.shape[:2]
        truth_corners = [tuple(c) for c in label["corners"]]
        truth_mm = ev.apply(ev.to_mm_matrix(truth_corners), label["darts"])
        corners, darts = ev.detect(net, rgb, None if args.cold else truth_corners)
        fit = ev.complete_corners(corners, None if args.cold else truth_corners)
        name = os.path.basename(photo)
        if fit is None:
            for t in truth_mm:
                missed_rows.append((name, ev.score_of(*t), boundary_distance(*t), "board not found"))
            continue
        to_mm = ev.to_mm_matrix(fit)
        darts = [d for d, (x, y) in zip(darts, ev.apply(to_mm, darts)) if math.hypot(x, y) <= ev.IGNORE_BEYOND_MM]
        kept = ev.keep_tips(darts, np.linalg.inv(to_mm), width, height)
        found_mm = ev.apply(to_mm, kept)
        matches, missed, spare = ev.compare(truth_mm, found_mm)
        extra += len(spare)
        for i in missed:
            missed_rows.append((name, ev.score_of(*truth_mm[i]), boundary_distance(*truth_mm[i]), "not found"))
        for i, j, err in matches:
            t, f = ev.score_of(*truth_mm[i]), ev.score_of(*found_mm[j])
            rows.append((name, t, f, err, boundary_distance(*truth_mm[i]), boundary_distance(*found_mm[j])))

    total = len(rows)
    wrong = [r for r in rows if r[1] != r[2]]
    print("photos %d, truth darts %d, matched %d, wrong score %d, not found %d, extra %d" % (photos, total + len(missed_rows), total, len(wrong), len(missed_rows), extra))
    print()

    print("Wrong scores by kind:")
    for k, n in Counter(kind(r[1], r[2]) for r in wrong).most_common():
        print("  %-26s %3d  (%.1f%% of matched darts)" % (k, n, 100.0 * n / max(total, 1)))

    print()
    print("Wrong scores by distance from the TRUE tip to the nearest line (mm):")
    for low, high in ((0, 1), (1, 2), (2, 3), (3, 5), (5, 10), (10, 999)):
        n = sum(low <= r[4] < high for r in wrong)
        print("  %3d-%-3d mm  %3d" % (low, min(high, 999), n))
    near = sum(r[4] < 3 for r in wrong)
    print("  -> %d of %d wrong scores (%.0f%%) had the real tip within 3 mm of a line" % (near, len(wrong), 100.0 * near / max(len(wrong), 1)))

    print()
    print("Wrong scores by tip error (mm between found and labelled tip):")
    for low, high in ((0, 1), (1, 2), (2, 4), (4, 8), (8, 25)):
        n = sum(low <= r[3] < high for r in wrong)
        print("  %3d-%-3d mm  %3d" % (low, high, n))

    print()
    print("Right scores: how close to a line was the real tip? (shows how many correct darts were 'lucky')")
    right = [r for r in rows if r[1] == r[2]]
    for low, high in ((0, 1), (1, 2), (2, 3), (3, 999)):
        print("  %3d-%-3d mm  %4d" % (low, min(high, 999), sum(low <= r[4] < high for r in right)))

    print()
    print("Accuracy by true ring:")
    by_ring = {}
    for r in rows:
        by_ring.setdefault(split(r[1])[0], []).append(r[1] == r[2])
    for ring, values in sorted(by_ring.items()):
        print("  %-5s %4d darts  %5.1f%% right" % (ring, len(values), 100.0 * sum(values) / len(values)))

    print()
    print("Not found (%d):" % len(missed_rows), dict(Counter(r[3] for r in missed_rows)), " by ring:", dict(Counter(split(r[1])[0] for r in missed_rows)))

    print()
    print("Worst wrong scores:")
    for r in sorted(wrong, key=lambda r: -r[3])[:15]:
        print("  %-34s real %-5s found %-5s tip error %5.1f mm, real tip %4.1f mm from a line" % (r[0], r[1], r[2], r[3], r[4]))

    if args.csv:
        with open(args.csv, "w", newline="") as handle:
            w = csv.writer(handle)
            w.writerow(["photo", "true", "found", "tip_error_mm", "true_line_mm", "found_line_mm"])
            w.writerows(rows)
        print("\nsaved", args.csv)


if __name__ == "__main__":
    main()
