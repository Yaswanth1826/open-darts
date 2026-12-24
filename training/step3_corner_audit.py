"""Step 3: which of the app's four corners is wrong when the calibration is far off (cal_shift_mm > 5)?

Reads the app corners from each photo and the reviewed corners from its labels, in time order, and reports per photo how many corners are
off by more than OFF_PX, whether a wrong corner is frozen (identical to the previous photo's while the reviewed one moved), and which index.

    python step3_corner_audit.py ../Screenshots ../models/step0/gameplay.json ../models/step0/corners.json
"""
import json
import os
import sys

import numpy as np

from from_captures import load_meta, labels_path

OFF_PX = 15.0


def find(root, name):
    for d in ("TrainingV3", "Training"):
        p = os.path.join(root, d, name)
        if os.path.exists(p):
            return p
    return None


def collect(root, gameplay, out):
    recs = sorted(json.load(open(gameplay)), key=lambda r: r["file"])
    rows = []
    for r in recs:
        p = find(root, r["file"])
        meta = load_meta(p) if p else None
        if not meta or len(meta.get("corners", [])) != 4:
            continue
        lab = json.load(open(labels_path(p)))
        if len(lab.get("corners", [])) != 4:
            continue
        rows.append({"file": r["file"], "shift": r["cal_shift_mm"], "app": meta["corners"], "truth": lab["corners"], "note": meta.get("note", "")})
    json.dump(rows, open(out, "w"))
    return rows


def audit(rows):
    bad = [i for i, r in enumerate(rows) if r["shift"] > 5]
    by_count = {}
    frozen = {k: 0 for k in range(4)}
    wrong_idx = {k: 0 for k in range(4)}
    lone_wrong = 0
    for i in bad:
        app = np.array(rows[i]["app"], float)
        truth = np.array(rows[i]["truth"], float)
        off = np.hypot(*(app - truth).T) > OFF_PX
        by_count[int(off.sum())] = by_count.get(int(off.sum()), 0) + 1
        if off.sum() == 1:
            lone_wrong += 1
        for k in np.flatnonzero(off):
            wrong_idx[int(k)] += 1
            if i > 0 and rows[i - 1]["file"][:8] == rows[i]["file"][:8]:
                before = np.array(rows[i - 1]["app"], float)[k]
                if np.hypot(*(before - app[k])) < 0.5 and np.hypot(*(np.array(rows[i - 1]["truth"], float)[k] - truth[k])) > 0.0:
                    frozen[int(k)] += 1
    print("photos with shift > 5 mm:", len(bad))
    print("number of corners off by >%d px:" % OFF_PX, dict(sorted(by_count.items())))
    print("photos with exactly one wrong corner:", lone_wrong)
    print("wrong corner index:", wrong_idx)
    print("wrong corner identical to the previous photo's (frozen):", frozen)


if __name__ == "__main__":
    root, gameplay, out = sys.argv[1:4]
    rows = json.load(open(out)) if os.path.exists(out) else collect(root, gameplay, out)
    audit(rows)
