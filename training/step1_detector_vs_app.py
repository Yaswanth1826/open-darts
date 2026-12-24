"""Step 1b: for photos the live app got wrong, does a single-frame run of the shipped detector reproduce the app's reading?

The app keeps a dart that the tracker confirmed over several looks; here the same frame is run through the shipped network
(flattened with the app's own corners, as the app's second pass does; no zoom pass) and compared with the app's list and the reviewed labels:
  extra app dart  - the frame detector also marks it  => detector error (persisted)   / does not => tracker, zoom pass or stale after a pull
  missed dart     - the frame detector finds it       => the tracker dropped or delayed it / does not => detector miss
  wrong score     - the frame detector's reading of that dart scores right => the tracker's first look was worse than this frame
Uses photos from FROM_DATE on (the current network was in use), all correction photos plus a random sample of the others.

    python step1_detector_vs_app.py run ../Screenshots OUT.json [N_OTHER]
    python step1_detector_vs_app.py summary OUT.json
"""
import json
import os
import random
import sys

import cv2
import numpy as np

import eval_real as er
from from_captures import labels_path, load_meta
from step1_gameplay_log import collect, pair, wire_mm

YOLOX = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "dartnet.tflite")
FROM_DATE = "20261210"
SAME_MM = 8.0


def near_any(p, pts, mm):
    return any(np.hypot(*(p - q)) <= mm for q in pts)


def one(net, path):
    meta = load_meta(path)
    lab = json.load(open(labels_path(path)))
    if lab.get("skip") or not lab.get("reviewed") or len(lab.get("corners", [])) != 4 or len(meta.get("corners", [])) != 4:
        return None
    rgb = cv2.cvtColor(cv2.imread(path), cv2.COLOR_BGR2RGB)
    h_gt = er.to_mm_matrix(lab["corners"])
    h_app = er.to_mm_matrix(meta["corners"])
    er.WEAK = True
    _, det_px = er.detect(net, rgb, meta["corners"])
    truth = er.apply(h_gt, lab["darts"])
    app = er.apply(h_gt, meta["darts"])
    det = er.apply(h_gt, det_px)
    pairs, missed, extra = pair(truth, app)
    rec = {"file": os.path.basename(path), "fix": meta.get("fix") is not None, "n_truth": len(truth), "n_app": len(app), "n_det": len(det), "extra": [], "missed": [], "wrong": [], "det_extra": []}
    for j in extra:
        d_truth = min((float(np.hypot(*(app[j] - t))) for t in truth), default=999.0)
        rec["extra"].append({"detector_has": bool(near_any(app[j], det, SAME_MM)), "beside_real_mm": d_truth, "x": float(app[j][0]), "y": float(app[j][1])})
    for i in missed:
        rec["missed"].append({"detector_has": bool(near_any(truth[i], det, SAME_MM)), "truth": er.score_of(*truth[i]), "wire_mm": wire_mm(*truth[i])})
    h_app_px = er.apply(h_app, meta["darts"])
    for i, j, _ in pairs:
        ts = er.score_of(*truth[i])
        if er.score_of(*h_app_px[j]) == ts:
            continue
        near = min(det, key=lambda q: np.hypot(*(q - truth[i])), default=None)
        has = near is not None and np.hypot(*(near - truth[i])) <= SAME_MM
        rec["wrong"].append({"truth": ts, "detector_has": bool(has), "detector_score": er.score_of(*near) if has else None})
    p2, _, det_extra = pair(truth, det)
    for j in det_extra:
        rec["det_extra"].append({"beside_real_mm": min((float(np.hypot(*(det[j] - t))) for t in truth), default=999.0)})
    rec["det_missed"] = len(truth) - len(p2)
    return rec


def run(root, out_path, n_other):
    net = er.Net(YOLOX)
    fixes, others = [], []
    for p in collect(root):
        f = os.path.basename(p)
        if f[:8] < FROM_DATE or not os.path.exists(labels_path(p)):
            continue
        (fixes if f.endswith("-fix.jpg") else others).append(p)
    random.seed(7)
    random.shuffle(others)
    todo = fixes + others[:n_other]
    out = []
    for k, p in enumerate(todo):
        r = one(net, p)
        if r:
            out.append(r)
        if k % 100 == 0:
            print(k, len(todo), flush=True)
            json.dump(out, open(out_path, "w"))
    json.dump(out, open(out_path, "w"))


def summary(path):
    R = json.load(open(path))
    for title, sel in (("correction photos", lambda r: r["fix"]), ("other gameplay photos (sample)", lambda r: not r["fix"])):
        rs = [r for r in R if sel(r)]
        ex = [e for r in rs for e in r["extra"]]
        ms = [m for r in rs for m in r["missed"]]
        wr = [w for r in rs for w in r["wrong"]]
        de = [d for r in rs for d in r["det_extra"]]
        print("\n==", title, len(rs), "photos")
        print("app EXTRA darts: %d | single-frame detector also marks it: %d (detector error persisted) | does not: %d (tracker / zoom pass / stale)" % (len(ex), sum(e["detector_has"] for e in ex), sum(not e["detector_has"] for e in ex)))
        for lo, hi, name in ((0, 40, "beside a real dart <40mm (flight/barrel/duplicate)"), (40, 1e9, "isolated (>=40mm from any real dart)")):
            g = [e for e in ex if lo <= e["beside_real_mm"] < hi]
            print("    %-52s %4d  detector has it: %d" % (name, len(g), sum(e["detector_has"] for e in g)))
        print("app MISSED darts: %d | frame detector finds it: %d (tracker dropped/delayed) | detector also misses: %d" % (len(ms), sum(m["detector_has"] for m in ms), sum(not m["detector_has"] for m in ms)))
        print("app WRONG-score darts: %d | frame detector reads the right score: %d | detector has dart but wrong score: %d | detector has nothing there: %d" % (len(wr), sum(w["detector_score"] == w["truth"] for w in wr), sum(w["detector_has"] and w["detector_score"] != w["truth"] for w in wr), sum(not w["detector_has"] for w in wr)))
        print("frame-detector own extras: %d (beside real dart %d, isolated %d), own misses: %d" % (len(de), sum(d["beside_real_mm"] < 40 for d in de), sum(d["beside_real_mm"] >= 40 for d in de), sum(r["det_missed"] for r in rs)))


if __name__ == "__main__":
    if sys.argv[1] == "run":
        run(sys.argv[2], sys.argv[3], int(sys.argv[4]) if len(sys.argv) > 4 else 600)
    else:
        summary(sys.argv[2])
