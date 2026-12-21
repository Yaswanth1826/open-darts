"""Corner consistency per session: the camera is fixed within a session, so a corner that jumps away from its neighbours is a label error.

    python audit_corners.py folder [folder ...] [--gap 120] [--px 2.0]

Photos are grouped into sessions by time gaps (> --gap seconds). Per session the median corners are printed with the spread, and
photos whose corners are more than --px pixels from the median of their neighbours (rolling window of 9 in time order) are listed.
"""
import argparse
import json
import os
import re

import numpy as np

STAMP = re.compile(r"(\d{8})-(\d{6})-(\d{3})")


def stamp(name):
    d, t, ms = STAMP.match(name).groups()
    return (int(d[4:6]) * 31 + int(d[6:])) * 86400 + int(t[:2]) * 3600 + int(t[2:4]) * 60 + int(t[4:]) + int(ms) / 1000


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folders", nargs="+")
    parser.add_argument("--gap", type=float, default=120)
    parser.add_argument("--px", type=float, default=2.0)
    args = parser.parse_args()
    frames = []
    for folder in args.folders:
        for root, _, names in os.walk(folder):
            for n in names:
                if n.endswith(".labels.json") and STAMP.match(n):
                    lab = json.load(open(os.path.join(root, n)))
                    if len(lab.get("corners", [])) == 4 and not lab.get("skip"):
                        frames.append((stamp(n), n[:-12], np.array(lab["corners"], float)))
    frames.sort(key=lambda f: f[0])
    sessions, cur = [], [frames[0]]
    for f in frames[1:]:
        if f[0] - cur[-1][0] > args.gap:
            sessions.append(cur)
            cur = []
        cur.append(f)
    sessions.append(cur)
    flagged = 0
    for s in sessions:
        c = np.stack([f[2] for f in s])
        med = np.median(c, axis=0)
        spread = np.linalg.norm(c - med, axis=2).max(axis=1)
        local = np.zeros(len(s))
        for i in range(len(s)):
            lo, hi = max(0, i - 4), min(len(s), i + 5)
            nb = np.median(np.delete(c[lo:hi], i - lo, axis=0), axis=0) if hi - lo > 1 else c[i]
            local[i] = np.linalg.norm(c[i] - nb, axis=1).max()
        bad = [(s[i][1], round(float(local[i]), 1)) for i in range(len(s)) if local[i] > args.px]
        flagged += len(bad)
        print(f"{s[0][1]}  n={len(s):3d}  max dev from median {spread.max():5.1f}px  median dev {np.median(spread):4.1f}px  jumps>{args.px}px: {len(bad)}")
        for name, d in bad[:6]:
            print(f"     {name}  {d}px")
    print("sessions", len(sessions), "flagged photos", flagged, "of", len(frames))


if __name__ == "__main__":
    main()
