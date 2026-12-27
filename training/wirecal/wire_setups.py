"""Offline analysis only: lists the camera/board setups in the reviewed photos (one row per session) by their reviewed corners.

    python -m wirecal.wire_setups OUT.json        # needs Screenshots\\Training*, Holdout*
Writes, per session (a gap over 20 minutes in the file-name time starts a new one): photo count, median corners, obliqueness
(smallest / largest singular value of the board-to-image Jacobian at the bull; 1 = square-on) and px per mm.
"""
import datetime as dt
import glob
import json
import os
import re
import sys

import numpy as np

from . import wire_geom as G

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
NAME = re.compile(r"(\d{8})-(\d{6})")
FOLDERS = ["Training", "Training201226-5-train", "Holdout", "Holdout2", "Training211226"]


def photos():
    seen = {}
    for f in FOLDERS:
        for p in glob.glob(os.path.join(ROOT, "Screenshots", f, "*.jpg")):
            name = os.path.basename(p)
            lab = p[:-4] + ".labels.json"
            if name in seen or not os.path.exists(lab) or name.endswith("-fix.jpg"):
                continue
            m = NAME.match(name)
            if not m:
                continue
            seen[name] = (dt.datetime.strptime(m.group(1) + m.group(2), "%Y%m%d%H%M%S"), p, lab)
    return sorted(seen.values(), key=lambda x: x[0])


def main(out):
    rows = []
    for t, p, lab in photos():
        d = json.load(open(lab))
        c = d.get("corners", [])
        if len(c) != 4 or not d.get("reviewed"):
            continue
        rows.append((t, p, np.array(c, float), len(d.get("darts", []))))
    sessions, cur, last = [], [], None
    for r in rows:
        if last is not None and (r[0] - last).total_seconds() > 1200:
            sessions.append(cur)
            cur = []
        cur.append(r)
        last = r[0]
    if cur:
        sessions.append(cur)
    result = []
    for i, s in enumerate(sessions):
        med = np.median(np.array([r[2] for r in s]), axis=0)
        H = G.board_to_image(med)
        ob, ppm = G.obliqueness(H)
        result.append({"id": i, "start": s[0][0].isoformat(), "n": len(s), "corners": med.tolist(), "oblique": ob, "ppm": ppm,
                       "files": [r[1] for r in s]})
        print("%3d %s n=%4d oblique=%.2f ppm=%.2f corners=%s" % (i, s[0][0].strftime("%Y-%m-%d %H:%M"), len(s), ob, ppm, np.round(med).astype(int).tolist()))
    json.dump(result, open(out, "w"))


if __name__ == "__main__":
    main(sys.argv[1])
