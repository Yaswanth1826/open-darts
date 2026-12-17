"""Draws a few training pairs so the labels can be checked by eye: before | after | section map over the after view | target.

    python training\\preview_pairs.py models\\pairs\\train.jsonl --out models\\pairs\\preview -n 12 [--jitter 3]

--jitter shifts the estimated corners by up to that many mm (as a drifted calibration would), while the section map still
follows the true corners; the wires in the map should stay on the wires in the picture.
"""
import argparse
import json
import os
import random

import cv2
import numpy as np

import sections


def colour_map(classes):
    out = np.zeros(classes.shape + (3,), np.uint8)
    sector, ring = (classes - 3) // 4, (classes - 3) % 4
    hue = (sector * 9 % 180).astype(np.uint8)
    val = np.select([ring == 0, ring == 1, ring == 2], [120, 255, 200], default=255).astype(np.uint8)
    sat = np.where(ring == 1, 255, np.where(ring == 3, 160, 90)).astype(np.uint8)
    hsv = np.stack([hue, sat, val], -1)
    out = cv2.cvtColor(hsv, cv2.COLOR_HSV2BGR)
    out[classes == 0] = 0
    out[classes == 1] = (0, 0, 255)
    out[classes == 2] = (0, 200, 0)
    return out


def render(sample, size, jitter_mm, rng):
    scale = sections.px_per_mm(size)
    views = {}
    for key in ("before", "after"):
        side = sample[key]
        photo = cv2.imread(side["photo"])
        true = np.float32(side["corners"])
        est = true + rng.uniform(-jitter_mm, jitter_mm, true.shape).astype(np.float32) * 4  # mm on the board is roughly 4 px in a photo
        view, h = sections.flatten(photo, est, size)
        views[key] = (view, h, sections.section_map(est, true, size))
    view_b, _, _ = views["before"]
    view_a, h_a, classes = views["after"]
    tips = sections.to_view(sample["after"]["darts"], h_a)
    new_tips = [tips[i] for i in sample["new"]]
    overlay = cv2.addWeighted(view_a, 0.55, colour_map(classes), 0.45, 0)
    target = view_a.copy()
    heat = sections.heatmap(new_tips, size)
    target[..., 2] = np.clip(target[..., 2] + heat * 255, 0, 255).astype(np.uint8)
    for x, y in tips:
        cv2.circle(overlay, (int(x), int(y)), 4, (255, 255, 255), 1)
    for x, y in new_tips:
        cv2.circle(overlay, (int(x), int(y)), 7, (0, 255, 255), 1)
    cv2.putText(target, " ".join(sample["new_scores"]) or "no new dart", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 255, 255), 2)
    cv2.putText(target, "%s gap %.1fs moved %.0fpx" % (sample["kind"], sample["gap_s"], sample["moved_px"]), (8, size - 10),
                cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1)
    return np.hstack([view_b, view_a, overlay, target])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest")
    parser.add_argument("--out", default="models/pairs/preview")
    parser.add_argument("-n", type=int, default=12)
    parser.add_argument("--size", type=int, default=384)
    parser.add_argument("--jitter", type=float, default=0.0, help="mm of corner drift to simulate")
    parser.add_argument("--only-new", action="store_true", help="only pairs that have a new dart")
    parser.add_argument("--moved", action="store_true", help="only pairs where the camera moved")
    parser.add_argument("--seed", type=int, default=1)
    args = parser.parse_args()
    rng = random.Random(args.seed)
    samples = [json.loads(line) for line in open(args.manifest)]
    if args.only_new:
        samples = [s for s in samples if s["new"]]
    if args.moved:
        samples = [s for s in samples if s["moved_px"] > 6]
    os.makedirs(args.out, exist_ok=True)
    nrng = np.random.RandomState(args.seed)
    for i, s in enumerate(rng.sample(samples, min(args.n, len(samples)))):
        cv2.imwrite(os.path.join(args.out, "%02d.jpg" % i), render(s, args.size, args.jitter, nrng), [cv2.IMWRITE_JPEG_QUALITY, 85])
    print("wrote", min(args.n, len(samples)), "previews to", args.out)


if __name__ == "__main__":
    main()
