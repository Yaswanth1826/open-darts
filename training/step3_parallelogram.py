"""Step 3: how good is the parallelogram guess for a missing corner, from reviewed corners alone (px, and as a share of the corner spread)?"""
import json
import sys

import numpy as np

rows = json.load(open(sys.argv[1]))
ring = [0, 3, 1, 2]
errs = []
for r in rows:
    t = np.array(r["truth"], float)
    size = np.ptp(t, axis=0).max()
    for m in range(4):
        at = ring.index(m)
        b, a, c = t[ring[(at + 3) % 4]], t[ring[(at + 1) % 4]], t[ring[(at + 2) % 4]]
        errs.append(np.hypot(*(b + a - c - t[m])) / size * 100)
e = np.array(errs)
print("parallelogram error as pct of the corner spread: median %.1f  p90 %.1f  p99 %.1f  max %.1f" % (np.median(e), np.percentile(e, 90), np.percentile(e, 99), e.max()))
big = [r for r in rows if r["shift"] > 5]
fr = []
for r in big:
    a = np.array(r["app"], float)
    t = np.array(r["truth"], float)
    off = np.hypot(*(a - t).T)
    if (off > 15).sum() == 1:
        fr.append(off.max() / np.ptp(t, axis=0).max() * 100)
print("single wrong corner error as pct of the corner spread: median %.1f p10 %.1f p90 %.1f" % (np.median(fr), np.percentile(fr, 10), np.percentile(fr, 90)))
