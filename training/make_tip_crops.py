"""Cuts the training crops for the tip refiner out of the reviewed photos, at native resolution and a fixed scale.

    python make_tip_crops.py out.npz [--train 9000] [--val 1500]

Every crop is axis aligned in the photo, 144 px wide and resampled so 1 mm of board is PX_PER_MM pixels (the scale of the board
plane at the tip, from the labelled corners). Positive crops are centred exactly on a labelled tip; negative crops are centred
on board points at least NEG_MM from every tip. train_tip_refine.py takes random 96 px windows out of them.
"""
import argparse
import os
import sys

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_data  # noqa: E402
import board_labels as bl  # noqa: E402
import dart_data  # noqa: E402

CROP = 144
PX_PER_MM = 2.5
NEG_MM = 16.0


def scale_at(to_mm, p):
    inv = np.linalg.inv(to_mm)
    m = bl.apply(to_mm, [p])[0][0]
    q = bl.apply(inv, [m, m + [1, 0], m + [0, 1]])[0]
    return float((np.hypot(*(q[1] - q[0])) + np.hypot(*(q[2] - q[0]))) / 2)


def crop_at(photo, p, s):
    f = PX_PER_MM / s
    m = np.float32([[f, 0, CROP / 2 - f * p[0]], [0, f, CROP / 2 - f * p[1]]])
    return cv2.warpAffine(photo, m, (CROP, CROP), flags=cv2.INTER_AREA if f < 1 else cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT)


def cut(items, n_pos, n_neg, rng):
    pos, neg, meta = [], [], []
    order = rng.permutation(len(items))
    for i in order:
        if len(pos) >= n_pos and len(neg) >= n_neg:
            break
        it = items[i]
        darts = dart_data.darts_for(it["photo"])
        if not len(darts):
            continue
        photo = cv2.imread(it["photo"], cv2.IMREAD_COLOR)
        if photo is None:
            continue
        to_mm = bl.photo_to_mm_matrix(np.float32(it["corners"]))
        tips_mm = bl.apply(to_mm, np.float64(darts))[0]
        if len(pos) < n_pos:
            for d in darts[:2]:
                s = scale_at(to_mm, d)
                pos.append(crop_at(photo, d, s))
                meta.append(s)
        if len(neg) < n_neg:
            for _ in range(2):
                a, r = rng.uniform(0, 2 * np.pi), 168 * np.sqrt(rng.uniform())
                m = np.array([r * np.cos(a), r * np.sin(a)])
                if np.min(np.hypot(*(tips_mm - m).T)) < NEG_MM:
                    continue
                p = bl.apply(np.linalg.inv(to_mm), [m])[0][0]
                neg.append(crop_at(photo, p, scale_at(to_mm, p)))
    return np.stack(pos), np.stack(neg), np.array(meta, np.float32)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--train", type=int, default=9000)
    ap.add_argument("--val", type=int, default=1500)
    a = ap.parse_args()
    m = board_data.manifest_v2()
    print({k: len(v) for k, v in m.items()})
    rng = np.random.default_rng(1)
    tr = [it for k, v in m.items() if "val" not in k for it in v]
    va = [it for k, v in m.items() if "val" in k for it in v]
    tp, tn, ts = cut(tr, a.train, a.train, rng)
    vp, vn, vs = cut(va, a.val, a.val, rng)
    print("train", len(tp), len(tn), "val", len(vp), len(vn), "px/mm native median", float(np.median(ts)))
    np.savez(a.out, train_pos=tp, train_neg=tn, val_pos=vp, val_neg=vn)


if __name__ == "__main__":
    main()
