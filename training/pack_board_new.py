"""Pack the oblique-angle sessions (-4, -5, Holdout2) as a small second pack: new_train / new_val.

    python training/pack_board_new.py [--out models/board_pack2.zip] [--gap 30] [--hold 0.25]

Photos that appear in several folders (same file name) are used once. Photos are ordered by time stamp and cut into blocks
of --gap (15) consecutive photos; every 4th whole block goes to new_val (neighbouring near-duplicates never straddle the
split), the rest to new_train.
Unzip next to the first pack; board_data.manifest_v2() reads both.
"""
import argparse
import datetime
import json
import os
import sys
import zipfile

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_data  # noqa: E402

FOLDERS = ["Training201226-4\\Training", "Training201226-5\\Training", "Training201226-5-train", "Holdout2"]


def stamp(path):
    n = os.path.basename(path)
    return datetime.datetime.strptime(n[:15], "%Y%m%d-%H%M%S").timestamp() + int(n[16:19]) / 1000


def collect():
    seen, items = set(), []
    for f in FOLDERS:
        for e in board_data.scan(os.path.join(board_data.ROOT, "Screenshots", f)):
            n = os.path.basename(e["photo"])
            if n not in seen:
                seen.add(n)
                items.append(e)
    return sorted(items, key=lambda e: stamp(e["photo"]))


def split(items, block=15, hold=0.25):
    """Consecutive blocks of `block` photos (time order); every 4th block is validation."""
    every = max(2, round(1 / hold))
    train, val = [], []
    for i, e in enumerate(items):
        (val if (i // block) % every == every - 1 else train).append(e)
    return train, val, (len(items) + block - 1) // block


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(board_data.ROOT, "models", "board_pack2.zip"))
    ap.add_argument("--max-side", type=int, default=960)
    ap.add_argument("--gap", type=float, default=15, help="photos per block")
    ap.add_argument("--hold", type=float, default=0.25)
    a = ap.parse_args()
    train, val, nseg = split(collect(), int(a.gap), a.hold)
    print("%d segments: %d train photos, %d val photos" % (nseg, len(train), len(val)))
    out = {"new_train": [], "new_val": []}
    with zipfile.ZipFile(a.out, "w", zipfile.ZIP_STORED) as z:
        for key, lst in (("new_train", train), ("new_val", val)):
            for i, e in enumerate(lst):
                img = cv2.imread(e["photo"], cv2.IMREAD_COLOR)
                corners = np.float64(e["corners"])
                s = a.max_side / max(img.shape[:2])
                if s < 1:
                    img = cv2.resize(img, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
                    corners = corners * s
                ok, buf = cv2.imencode(".jpg", img, [cv2.IMWRITE_JPEG_QUALITY, 93])
                name = "photos2/%s_%04d.jpg" % (key, i)
                z.writestr(name, buf.tobytes())
                out[key].append({"photo": name, "corners": corners.tolist()})
        z.writestr("manifest2.json", json.dumps(out))
    print("wrote %s (%.0f MB)" % (a.out, os.path.getsize(a.out) / 1e6))


if __name__ == "__main__":
    main()
