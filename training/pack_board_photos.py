"""Pack the reviewed photos of the BoardNet manifest into one zip for a cloud machine.

    python training/pack_board_photos.py [--out models/board_pack.zip] [--max-side 960]

The zip holds photos/<n>.jpg and manifest.json (relative paths + the four corners; corners are rescaled if a photo is shrunk).
Only reviewed photos with four corners are included; no darts labels, no other data. Keep the zip private (your own photos).
Unzip it on the cloud machine and set BOARD_PACK to the folder (cloud_board.py does both).
"""
import argparse
import json
import os
import sys
import zipfile

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_data  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(board_data.ROOT, "models", "board_pack.zip"))
    ap.add_argument("--max-side", type=int, default=960, help="shrink photos whose longer side is bigger (corners are scaled too)")
    ap.add_argument("--limit", type=int, default=0, help="only the first N photos per split (for testing)")
    a = ap.parse_args()
    m = board_data.manifest()
    out = {"train": [], "val": []}
    with zipfile.ZipFile(a.out, "w", zipfile.ZIP_STORED) as z:
        for split in ("train", "val"):
            for i, e in enumerate(m[split][:a.limit] if a.limit else m[split]):
                img = cv2.imread(e["photo"], cv2.IMREAD_COLOR)
                if img is None:
                    continue
                corners = np.float64(e["corners"])
                s = a.max_side / max(img.shape[:2])
                if s < 1:
                    img = cv2.resize(img, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
                    corners = corners * s
                ok, buf = cv2.imencode(".jpg", img, [cv2.IMWRITE_JPEG_QUALITY, 93])
                name = "photos/%s_%05d.jpg" % (split, i)
                z.writestr(name, buf.tobytes())
                out[split].append({"photo": name, "corners": corners.tolist()})
        z.writestr("manifest.json", json.dumps(out))
    print("packed %d train + %d val photos into %s (%.2f GB)" % (len(out["train"]), len(out["val"]), a.out, os.path.getsize(a.out) / 1e9))


if __name__ == "__main__":
    main()
