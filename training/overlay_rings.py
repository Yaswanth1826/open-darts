"""Draws the board flattened with its labelled corners and the nominal rings and wires on top, to judge corner quality by eye.

    python overlay_rings.py out_dir photo1.jpg photo2.jpg ...

If the rings sit on the printed rings everywhere, the corners are good. If the treble/double rings are off only on one side,
the corners are off (or the camera is so oblique that the wire height shows).
"""
import json
import math
import os
import sys

import cv2
import numpy as np

import sections as S

SIZE = 900


def draw(photo, corners):
    view, _ = S.flatten(photo, corners, SIZE)
    ppm = S.px_per_mm(SIZE)
    c = SIZE / 2
    for r in (S.TREBLE_MM[0], S.TREBLE_MM[1], S.DOUBLE_MM, S.BOARD_MM):
        cv2.circle(view, (int(c), int(c)), int(round(r * ppm)), (0, 255, 255), 1, cv2.LINE_AA)
    for k in range(20):
        a = math.radians(k * 18 + 9)
        p0 = (c + 15 * ppm * math.sin(a), c - 15 * ppm * math.cos(a))
        p1 = (c + S.BOARD_MM * ppm * math.sin(a), c - S.BOARD_MM * ppm * math.cos(a))
        cv2.line(view, (int(p0[0]), int(p0[1])), (int(p1[0]), int(p1[1])), (0, 255, 0), 1, cv2.LINE_AA)
    return view


def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    for path in sys.argv[2:]:
        label = json.load(open(path[:-4] + ".labels.json"))
        view = draw(cv2.imread(path), label["corners"])
        cv2.imwrite(os.path.join(out, os.path.basename(path)), view)


if __name__ == "__main__":
    main()
