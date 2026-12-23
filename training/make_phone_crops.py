"""Cuts refiner crops from the click-labelled phone photos (label_phone_tips.py output).

    python make_phone_crops.py photos_dir labels.json out.npz [--val 25]
The last --val photos (time order) are held out. Crops match make_tip_crops.py (144 px, 2.5 px per board mm).
"""
import argparse
import json
import os
import sys

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_labels as bl  # noqa: E402
from make_tip_crops import crop_at  # noqa: E402

NEG_MM = 16
NEG_PER_PHOTO = 12


def scale(to_photo, p):
    o = bl.apply(to_photo, [p])[0][0]
    a = bl.apply(to_photo, [[p[0] + 1, p[1]]])[0][0]
    b = bl.apply(to_photo, [[p[0], p[1] + 1]])[0][0]
    return (np.hypot(*(a - o)) + np.hypot(*(b - o))) / 2


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("photos")
    ap.add_argument("labels")
    ap.add_argument("out")
    ap.add_argument("--val", type=int, default=25)
    a = ap.parse_args()
    data = json.load(open(a.labels))
    names = sorted(k for k, v in data.items() if v["to_photo"] is not None and v["tips"])
    rng = np.random.default_rng(1)
    out = {k: [] for k in ("train_pos", "train_neg", "val_pos", "val_neg")}
    for i, f in enumerate(names):
        split = "val" if i >= len(names) - a.val else "train"
        photo = cv2.imread(os.path.join(a.photos, f))
        to_photo = np.array(data[f]["to_photo"])
        tips = np.array(data[f]["tips"])
        for t in tips:
            out[split + "_pos"].append(crop_at(photo, bl.apply(to_photo, [t])[0][0], scale(to_photo, t)))
        got = 0
        while got < NEG_PER_PHOTO:
            ang, rad = rng.uniform(0, 2 * np.pi), 150 * np.sqrt(rng.uniform())
            p = np.array([rad * np.cos(ang), rad * np.sin(ang)])
            if np.min(np.hypot(*(tips - p).T)) < NEG_MM:
                continue
            out[split + "_neg"].append(crop_at(photo, bl.apply(to_photo, [p])[0][0], scale(to_photo, p)))
            got += 1
    np.savez_compressed(a.out, **{k: np.stack(v) for k, v in out.items()})
    print({k: len(v) for k, v in out.items()})


if __name__ == "__main__":
    main()
