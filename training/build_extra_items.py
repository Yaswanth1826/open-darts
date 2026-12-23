"""Turns DeepDarts and DartScribe into classifier items: {photo, corners (4x2 px, cal1..cal4), darts (Nx2 px), flat, split}.

python build_extra_items.py EXTRA_ROOT OUT.json     EXTRA_ROOT holds deepdarts/ and dartscribe/ (see the upload tar)
"""
import json
import os
import sys

import numpy as np
import pandas as pd
from PIL import Image

import board_labels as bl
import sections
from prepare_deepdarts import split_of


def keep_on_board(corners, darts):
    if not len(darts):
        return []
    to_mm = bl.photo_to_mm_matrix(np.float32(corners))
    mm = bl.apply(to_mm, np.float64(darts))[0]
    return [d for d, p in zip(darts, mm) if np.hypot(*p) <= sections.BOARD_MM + 2]


def deepdarts(root):
    df = pd.read_pickle(os.path.join(root, "deepdarts", "labels.pkl"))
    out = []
    for _, r in df.iterrows():
        path = os.path.join(root, "deepdarts", "cropped_images", "800", r.img_folder, r.img_name)
        if not os.path.exists(path):
            continue
        w, h = Image.open(path).size
        xy = np.array(r.xy, float)
        if len(xy) < 5:
            continue
        px = xy * [w, h]
        darts = keep_on_board(px[:4], px[4:])
        if darts:
            out.append({"photo": path, "corners": px[:4].tolist(), "darts": np.array(darts).tolist(), "flat": True,
                        "split": {"train": "train", "val": "train", "test": "test"}[split_of(r.img_folder)], "src": "deepdarts"})
    return out


def dartscribe(root):
    base = os.path.join(root, "dartscribe", "yolo_darts")
    out = []
    for split in ("train", "val", "test"):
        for name in os.listdir(os.path.join(base, "labels", split)):
            img = os.path.join(base, "images", split, name[:-4] + ".jpg")
            if not os.path.exists(img):
                continue
            w, h = Image.open(img).size
            corners, darts = {}, []
            for line in open(os.path.join(base, "labels", split, name)):
                c, x, y = line.split()[:3]
                c = int(c)
                if c == 0:
                    darts.append([float(x) * w, float(y) * h])
                else:
                    corners[c] = [float(x) * w, float(y) * h]
            if len(corners) != 4 or not darts:
                continue
            cs = [corners[i] for i in (1, 2, 3, 4)]
            darts = keep_on_board(cs, np.array(darts))
            if darts:
                out.append({"photo": img, "corners": cs, "darts": np.array(darts).tolist(), "flat": name.endswith("_flat.txt") or "flat" in name,
                            "split": "test" if split != "train" else "train", "src": "dartscribe"})
    return out


if __name__ == "__main__":
    items = deepdarts(sys.argv[1]) + dartscribe(sys.argv[1])
    for src in ("deepdarts", "dartscribe"):
        for sp in ("train", "test"):
            print(src, sp, sum(1 for i in items if i["src"] == src and i["split"] == sp))
    with open(sys.argv[2], "w") as f:
        json.dump(items, f)
