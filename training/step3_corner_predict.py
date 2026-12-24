"""Step 3: how reliable is moving a missing corner with an affine map of the other three? (reviewed corners only)

For each pair of consecutive photos (same session, < GAP_S apart) one corner of the second is hidden and predicted from the first photo's
four corners and the second photo's other three: (a) frozen = the old position, (b) affine = the old position moved by the affine map that
carries the three seen corners to their new place. Error is in px and as a share of the corner spread. Grouped by how far the board moved
and by how oblique the view is (ratio of the two diagonals of the corner quadrilateral).

    python step3_corner_predict.py ../models/step0/corners.json
"""
import json
import sys
from datetime import datetime

import numpy as np

GAP_S = 10.0
MODEL = np.array([[np.sin(np.radians(a)), np.cos(np.radians(a))] for a in (0, 0, 0, 0)])  # placeholder, model points not needed for affine on pixels


def stamp(name):
    base = name.replace("\\", "/").split("/")[-1]
    d, t = base.split("-")[:2]
    return datetime.strptime(d + t, "%Y%m%d%H%M%S").timestamp()


def affine(src, dst):
    a = np.hstack([src, np.ones((3, 1))])
    return np.linalg.solve(a, dst)


def main(path):
    rows = sorted(json.load(open(path)), key=lambda r: r["file"].replace("\\", "/").split("/")[-1])
    out = []
    for prev, cur in zip(rows, rows[1:]):
        if abs(stamp(cur["file"]) - stamp(prev["file"])) > GAP_S:
            continue
        p = np.array(prev["truth"], float)
        c = np.array(cur["truth"], float)
        spread = np.ptp(c, axis=0).max()
        move = np.hypot(*(c - p).T).max() / spread * 100
        d1, d2 = np.hypot(*(c[0] - c[1])), np.hypot(*(c[2] - c[3]))
        oblique = max(d1, d2) / max(1e-9, min(d1, d2))
        for k in range(4):
            ids = [i for i in range(4) if i != k]
            m = affine(p[ids], c[ids])
            pred = np.append(p[k], 1.0) @ m
            out.append((move, oblique, np.hypot(*(p[k] - c[k])) / spread * 100, np.hypot(*(pred - c[k])) / spread * 100))
    a = np.array(out)
    print("corner predictions:", len(a))
    for lo, hi in ((0, 0.5), (0.5, 3), (3, 10), (10, 1e9)):
        s = a[(a[:, 0] >= lo) & (a[:, 0] < hi)]
        if len(s):
            print("board moved %5.1f-%5.0f pct of spread: n=%5d frozen err median %.2f p95 %.2f | affine err median %.2f p95 %.2f max %.2f" %
                  (lo, min(hi, 999), len(s), np.median(s[:, 2]), np.percentile(s[:, 2], 95), np.median(s[:, 3]), np.percentile(s[:, 3], 95), s[:, 3].max()))
    for lo, hi in ((1, 1.15), (1.15, 1.4), (1.4, 99)):
        s = a[(a[:, 1] >= lo) & (a[:, 1] < hi) & (a[:, 0] >= 0.5)]
        if len(s):
            print("oblique %.2f-%.2f (moved>=0.5): n=%5d affine err median %.2f p95 %.2f; frozen median %.2f" % (lo, hi, len(s), np.median(s[:, 3]), np.percentile(s[:, 3], 95), np.median(s[:, 2])))


main(sys.argv[1])
