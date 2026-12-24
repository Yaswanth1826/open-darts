"""Contact sheets of failures from step0_failure_analysis.py, for looking at them by eye.

    python step0_montage.py RESULTS.json SET SYSTEM COND KIND N OUT.png [SEED]
KIND: extra (found tip matching no label), displaced (matched but 8-25 mm off), wrong (matched, wrong score), missed (label with no tip)
Green ring = labelled tip. Every system's tips for that condition are drawn: red = the system under study, yellow = YOLOX,
cyan = raw DartNet, magenta = refined DartNet. Each tile is about 130 mm wide around the event.
"""
import json
import math
import os
import random
import sys

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import eval_real as er  # noqa: E402
import step0_failure_analysis as s0  # noqa: E402

TILE = 340
HALF_MM = 65
COLORS = {"yolox": (0, 220, 255), "dart_raw": (255, 255, 0), "dart_ref": (255, 0, 255), "dart_ref_rej": (255, 0, 255)}


def events(rec, system, cond, kind):
    a = s0.analyse(rec, system, cond)
    if a is None:
        return []
    out = []
    if kind == "missed_all":
        out = [rec["truth_px"][i] for i, (found_by, _) in enumerate(s0.missed_sets(rec, cond)) if not found_by & {"yolox", "dart_raw", "dart_ref"}]
    elif kind == "missed":
        out = [rec["truth_px"][i] for i in a["missed"]]
    elif kind == "extra":
        out = [a["found"][j]["px"] for j in a["extra"]]
    elif kind == "displaced":
        out = [rec["truth_px"][i] for i, j, e in a["matches"] if e > s0.LOC_MM]
    elif kind == "wrong":
        out = [rec["truth_px"][i] for i, j, e in a["matches"] if er.score_of(*a["truth_mm"][i]) != er.score_of(*a["found"][j]["mm_cal"])]
    return out


def tile(rec, centre, system, cond, label):
    img = cv2.imread(rec["photo"])
    h_gt = er.to_mm_matrix([tuple(c) for c in rec["corners"]])
    inv = np.linalg.inv(h_gt)
    mm_c = er.apply(h_gt, [centre])[0]
    ex = er.apply(inv, [[mm_c[0] + 1, mm_c[1]]])[0]
    ey = er.apply(inv, [[mm_c[0], mm_c[1] + 1]])[0]
    px_per_mm = (math.hypot(*(ex - centre)) + math.hypot(*(ey - centre))) / 2
    half = HALF_MM * px_per_mm
    k = TILE / (2 * half)
    m = np.array([[k, 0, TILE / 2 - k * centre[0]], [0, k, TILE / 2 - k * centre[1]]], np.float32)
    t = cv2.warpAffine(img, m, (TILE, TILE), flags=cv2.INTER_CUBIC, borderValue=(114, 114, 114))

    def pt(p):
        return (int(round(k * p[0] + m[0, 2])), int(round(k * p[1] + m[1, 2])))
    for p in rec["truth_px"]:
        cv2.circle(t, pt(p), 9, (0, 255, 0), 1)
    for sysname in ("yolox", "dart_raw", "dart_ref"):
        found = rec["systems"].get(f"{sysname}/{cond}") or []
        for f in found:
            cv2.drawMarker(t, pt(f["px"]), COLORS[sysname], cv2.MARKER_CROSS, 12, 1)
    for f in rec["systems"].get(f"{system}/{cond}") or []:
        cv2.drawMarker(t, pt(f["px"]), (0, 0, 255), cv2.MARKER_TILTED_CROSS, 16, 2)
    cv2.putText(t, label, (4, 14), cv2.FONT_HERSHEY_SIMPLEX, 0.42, (255, 255, 255), 1, cv2.LINE_AA)
    cv2.rectangle(t, (0, 0), (TILE - 1, TILE - 1), (60, 60, 60), 1)
    return t


def main():
    path, name, system, cond, kind, n, out = sys.argv[1:8]
    seed = int(sys.argv[8]) if len(sys.argv) > 8 else 0
    records = [r for r in json.load(open(path)) if r["set"] == name]
    pool = []
    for r in records:
        for c in events(r, system, cond, kind):
            pool.append((r, c))
    print(f"{len(pool)} {kind} events in {name} for {system}/{cond}")
    random.Random(seed).shuffle(pool)
    pool = pool[:int(n)]
    tiles = [tile(r, c, system, cond, f"{i} {os.path.splitext(os.path.basename(r['photo']))[0][-14:]}") for i, (r, c) in enumerate(pool)]
    cols = 4
    while len(tiles) % cols:
        tiles.append(np.zeros((TILE, TILE, 3), np.uint8))
    rows = [np.hstack(tiles[i:i + cols]) for i in range(0, len(tiles), cols)]
    cv2.imwrite(out, np.vstack(rows))
    print("wrote", out)


if __name__ == "__main__":
    main()
