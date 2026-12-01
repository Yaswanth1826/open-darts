"""Experiment: a zoom pass around each sure dart to find a second tip that nearly touches it.

    python eval_zoom.py ../Screenshots/Holdout --zoom 3 --min 0.3 [--weak]
Same options as eval_real.py; --zoom is the magnification, --min the lowest score a zoomed mark needs.
"""
import math
import os
import sys

import cv2
import numpy as np

import eval_real as ev

ZOOM = 3
MIN = 0.3
REACH_MM = 16.0
DEDUPE_MM = 3.0


def zoom_marks(net, flat, sure):
    window = ev.SIZE / ZOOM
    extra = []
    for sx, sy in sure:
        x0 = min(max(sx - window / 2, 0), ev.SIZE - window)
        y0 = min(max(sy - window / 2, 0), ev.SIZE - window)
        m = np.float32([[ZOOM, 0, -x0 * ZOOM], [0, ZOOM, -y0 * ZOOM]])
        crop = cv2.warpAffine(flat, m, (ev.SIZE, ev.SIZE), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_CONSTANT, borderValue=(ev.PAD,) * 3)
        for cls, conf, x, y in net.run(crop, min_score=MIN):
            if cls != 0:
                continue
            fx, fy = x0 + x / ZOOM, y0 + y / ZOOM
            gap = math.hypot(fx - sx, fy - sy) / ev.MM_TO_FLAT
            if gap <= REACH_MM:
                extra.append((fx, fy, conf))
    return extra


def flattened(net, rgb, corners, tips=None):
    flat_to_frame = cv2.getPerspectiveTransform(ev.flat_corners(), np.float32(corners))
    flat = cv2.warpPerspective(rgb, flat_to_frame, (ev.SIZE, ev.SIZE), flags=cv2.WARP_INVERSE_MAP | cv2.INTER_LINEAR, borderValue=(ev.PAD,) * 3)

    def to_frame(x, y):
        v = flat_to_frame @ np.array([x, y, 1.0])
        return (v[0] / v[2], v[1] / v[2])

    found = net.run(flat)
    cal, darts = ev.read(found, to_frame, None, weak=ev.WEAK)
    sure = [(d[2], d[3]) for d in found if d[0] == 0 and d[1] >= ev.DART_SCORE]
    have = [(d[2], d[3]) for d in found if d[0] == 0 and d[1] >= ev.DART_SCORE]
    for fx, fy, _ in sorted(zoom_marks(net, flat, sure), key=lambda e: -e[2]):
        if all(math.hypot(fx - x, fy - y) / ev.MM_TO_FLAT > DEDUPE_MM for x, y in have):
            have.append((fx, fy))
            darts.append(to_frame(fx, fy))
    return cal, darts


if __name__ == "__main__":
    args = sys.argv[1:]
    for flag in ("--zoom", "--min"):
        if flag in args:
            i = args.index(flag)
            value = float(args[i + 1])
            ZOOM, MIN = (value, MIN) if flag == "--zoom" else (ZOOM, value)
            del args[i:i + 2]
    sys.argv = [sys.argv[0]] + args
    ev.flattened = flattened
    ev.main()
