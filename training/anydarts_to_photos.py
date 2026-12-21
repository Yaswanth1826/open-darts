"""Turns the AnyDarts eval set (YOLO labels, made by the notes in HANDOFF.md) into photos + .labels.json for eval_real.py.

    python anydarts_to_photos.py D:\\darts\\anydarts\\eval D:\\darts\\anydarts\\eval_photos

Class 0 is the dart tip, classes 1-4 are cal1-cal4, in pixels of the 800 x 800 picture. Evaluation only: never train on it.
"""
import json
import os
import shutil
import sys

import cv2


def main(src, out):
    os.makedirs(out, exist_ok=True)
    count = 0
    for name in sorted(os.listdir(f"{src}/images")):
        stem = os.path.splitext(name)[0]
        image = cv2.imread(f"{src}/images/{name}")
        if image is None:
            continue
        h, w = image.shape[:2]
        corners = {}
        darts = []
        for line in open(f"{src}/labels/{stem}.txt").read().split("\n"):
            p = line.split()
            if len(p) != 5:
                continue
            c, x, y = int(p[0]), float(p[1]) * w, float(p[2]) * h
            if c == 0:
                darts.append([x, y])
            else:
                corners[c] = [x, y]
        if len(corners) != 4:
            continue
        shutil.copy(f"{src}/images/{name}", f"{out}/{stem}.jpg")
        json.dump({"corners": [corners[i] for i in (1, 2, 3, 4)], "darts": darts}, open(f"{out}/{stem}.labels.json", "w"))
        count += 1
    print(count, "photos written to", out)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
