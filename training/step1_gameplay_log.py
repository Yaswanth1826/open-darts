"""Step 1: how accurate was the live app on real gameplay photos, and where do its errors come from?

Every photo saved by the app holds the app's own reading in the JPEG comment (corners, darts, and for a correction the "fix"),
and the owner reviewed the labels (.labels.json: corrected corners and darts). Comparing the two gives, with no model run:
  - accuracy by ring class (single / double / treble / bull) and by distance to the nearest wire,
  - missed darts, wrong scores and extra darts (phantoms/duplicates) separately,
  - wrong scores split into calibration (right once the labelled corners are used) and detector (still wrong; distance given).
Caveat: the labelling tool starts from the app's reading, so tips the owner did not move are counted as correct to within a few px.

    python step1_gameplay_log.py log ../Screenshots OUT.json
    python step1_gameplay_log.py summary OUT.json
"""
import json
import math
import os
import sys
import collections

import numpy as np

import eval_real as er
from from_captures import labels_path, load_meta

MATCH_MM = 25.0
CROWD_MM = 40.0
WIRES_R = (6.35, 15.9, 97.0, 105.0, 162.0, 170.0)


def ring_class(label):
    return {"DB": "bull", "SB": "bull25", "miss": "miss"}.get(label, label[0])


def wire_mm(x, y):
    r = math.hypot(x, y)
    best = min(abs(r - w) for w in WIRES_R)
    if r > 15.9:
        a = (math.degrees(math.atan2(x, -y)) + 9) % 18
        best = min(best, r * math.radians(min(a, 18 - a)))
    return best


def pair(truth, found):
    """Greedy nearest matching (board mm). Returns [(t, f, dist)], unmatched truth, unmatched found."""
    cand = sorted((float(np.hypot(*(t - f))), i, j) for i, t in enumerate(truth) for j, f in enumerate(found))
    used_t, used_f, out = set(), set(), []
    for d, i, j in cand:
        if d > MATCH_MM:
            break
        if i in used_t or j in used_f:
            continue
        used_t.add(i)
        used_f.add(j)
        out.append((i, j, d))
    return out, [i for i in range(len(truth)) if i not in used_t], [j for j in range(len(found)) if j not in used_f]


def analyse_photo(path):
    meta = load_meta(path)
    lp = labels_path(path)
    if not meta or not os.path.exists(lp):
        return None
    lab = json.load(open(lp))
    if lab.get("skip") or not lab.get("reviewed") or len(lab.get("corners", [])) != 4 or len(meta.get("corners", [])) != 4:
        return None
    h_gt = er.to_mm_matrix(lab["corners"])
    h_app = er.to_mm_matrix(meta["corners"])
    truth = er.apply(h_gt, lab["darts"])
    app_px = meta["darts"]
    found_gt = er.apply(h_gt, app_px)
    found_app = er.apply(h_app, app_px)
    pairs, missed, extra = pair(truth, found_gt)
    rec = {"file": os.path.basename(path), "fix": meta.get("fix"), "n_truth": len(truth), "n_app": len(app_px),
           "cal_shift_mm": float(np.mean([np.hypot(*(er.apply(h_gt, [c])[0] - er.apply(h_app, [c])[0])) for c in lab["corners"]])),
           "darts": [], "missed": [], "extra": []}
    for i, j, d in pairs:
        ts = er.score_of(*truth[i])
        a_app = er.score_of(*found_app[j])
        a_gt = er.score_of(*found_gt[j])
        cause = None
        if a_app != ts:
            cause = "calibration" if a_gt == ts else "detector"
        rec["darts"].append({"truth": ts, "app": a_app, "cause": cause, "err_mm": d, "wire_mm": wire_mm(*truth[i]),
                              "gt_x": float(truth[i][0]), "gt_y": float(truth[i][1])})
    for i in missed:
        near = min((float(np.hypot(*(truth[i] - truth[k]))) for k in range(len(truth)) if k != i), default=999.0)
        rec["missed"].append({"truth": er.score_of(*truth[i]), "wire_mm": wire_mm(*truth[i]), "neighbour_mm": near})
    for j in extra:
        near = min((float(np.hypot(*(found_gt[j] - t))) for t in truth), default=999.0)
        rec["extra"].append({"app": er.score_of(*found_app[j]), "neighbour_mm": near})
    return rec


def collect(root):
    seen, out = set(), []
    for dirpath, _, files in os.walk(root):
        for f in sorted(files):
            if f.lower().endswith(".jpg") and f not in seen:
                seen.add(f)
                out.append(os.path.join(dirpath, f))
    return out


def cmd_log(root, out_path):
    recs = []
    paths = collect(root)
    for k, p in enumerate(paths):
        r = analyse_photo(p)
        if r:
            recs.append(r)
        if k % 2000 == 0:
            print(k, len(paths), len(recs), flush=True)
    json.dump(recs, open(out_path, "w"))
    print("photos analysed", len(recs))


def pct(a, b):
    return "%5.1f%%" % (100 * a / b) if b else "   n/a"


def cmd_summary(path):
    recs = json.load(open(path))
    for title, sel in (("ALL gameplay photos", lambda r: True), ("photos saved at a player correction (fix)", lambda r: r["fix"] is not None),
                       ("photos NOT saved at a correction", lambda r: r["fix"] is None)):
        rs = [r for r in recs if sel(r)]
        print("\n==", title, "-", len(rs), "photos")
        per = collections.defaultdict(lambda: collections.Counter())
        for r in rs:
            for d in r["darts"]:
                c = per[ring_class(d["truth"])]
                c["n"] += 1
                c["ok"] += d["cause"] is None
                c["cal"] += d["cause"] == "calibration"
                c["det"] += d["cause"] == "detector"
            for m in r["missed"]:
                c = per[ring_class(m["truth"])]
                c["n"] += 1
                c["missed"] += 1
        print("%-8s %6s %8s %8s %8s %8s %8s" % ("truth", "darts", "correct", "wrongCal", "wrongDet", "missed", "found&right"))
        for k in ("S", "D", "T", "bull25", "bull", "miss"):
            c = per[k]
            if c["n"]:
                print("%-8s %6d %8s %8d %8d %8d %8s" % (k, c["n"], pct(c["ok"], c["n"]), c["cal"], c["det"], c["missed"], pct(c["ok"], c["n"] - c["missed"])))
        n = sum(c["n"] for c in per.values())
        ok = sum(c["ok"] for c in per.values())
        print("all      %6d %8s" % (n, pct(ok, n)))
        ex = [e for r in rs for e in r["extra"]]
        print("extra (phantom/duplicate) darts:", len(ex), " beside a real dart (<%d mm): %d  isolated: %d" % (CROWD_MM, sum(e["neighbour_mm"] < CROWD_MM for e in ex), sum(e["neighbour_mm"] >= CROWD_MM for e in ex)))
        ms = [m for r in rs for m in r["missed"]]
        print("missed darts:", len(ms), " crowded (neighbour <%d mm): %d  isolated: %d" % (CROWD_MM, sum(m["neighbour_mm"] < CROWD_MM for m in ms), sum(m["neighbour_mm"] >= CROWD_MM for m in ms)))
        wr = [d for r in rs for d in r["darts"] if d["cause"] == "detector"]
        if wr:
            print("detector-wrong error distance (mm): <3: %d  3-10: %d  >10: %d" % (sum(d["err_mm"] < 3 for d in wr), sum(3 <= d["err_mm"] < 10 for d in wr), sum(d["err_mm"] >= 10 for d in wr)))
        buckets = [(0, 1.5), (1.5, 3), (3, 6), (6, 400)]
        print("accuracy by distance of the true tip to the nearest wire:")
        for lo, hi in buckets:
            ds = [d for r in rs for d in r["darts"] if lo <= d["wire_mm"] < hi]
            ms2 = [m for r in rs for m in r["missed"] if lo <= m["wire_mm"] < hi]
            n2 = len(ds) + len(ms2)
            print("   %4.1f-%5.1f mm  %6d darts  correct %s  wrong %d  missed %d" % (lo, min(hi, 99), n2, pct(sum(d["cause"] is None for d in ds), n2), sum(d["cause"] is not None for d in ds), len(ms2)))
    shifts = [r["cal_shift_mm"] for r in recs]
    print("\napp corners vs reviewed corners, mean corner shift (mm at the board): median %.2f  p95 %.2f  >2 mm: %d of %d photos" % (np.median(shifts), np.percentile(shifts, 95), sum(s > 2 for s in shifts), len(shifts)))


if __name__ == "__main__":
    if sys.argv[1] == "log":
        cmd_log(sys.argv[2], sys.argv[3])
    else:
        cmd_summary(sys.argv[2])
