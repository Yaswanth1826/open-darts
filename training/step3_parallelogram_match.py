"""Step 3: is a single wrong app corner the parallelogram guess from the other three app corners?"""
import json
import sys

import numpy as np

rows = json.load(open(sys.argv[1]))
ring = [0, 3, 1, 2]
dist = []
n = 0
for r in rows:
    if r["shift"] <= 5:
        continue
    a = np.array(r["app"], float)
    t = np.array(r["truth"], float)
    off = np.hypot(*(a - t).T) > 15
    if off.sum() != 1:
        continue
    m = int(np.flatnonzero(off)[0])
    at = ring.index(m)
    b, c, x = a[ring[(at + 3) % 4]], a[ring[(at + 1) % 4]], a[ring[(at + 2) % 4]]
    guess = b + c - x
    dist.append(np.hypot(*(guess - a[m])) / np.ptp(t, axis=0).max() * 100)
d = np.array(dist)
print("single-wrong-corner photos: %d" % len(d))
print("distance from app corner to parallelogram guess (pct of spread): median %.2f p90 %.2f; within 1 pct: %d, within 3 pct: %d" % (np.median(d), np.percentile(d, 90), (d < 1).sum(), (d < 3).sum()))
