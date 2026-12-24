"""Step 0: where do YOLOX, raw DartNet and DartNet + tip refiner fail? Inference only, no training, nothing is changed.

    python step0_failure_analysis.py run OUT.json NAME=FOLDER [NAME=FOLDER ...]
    python step0_failure_analysis.py summary OUT.json

Every photo needs a .labels.json (corners + dart tips, from label_photos.py or anydarts_to_photos.py). All systems see the
same photos with the same matching rules. Two calibration conditions:
  gt    the labelled corners are the calibration (YOLOX gets them as its hint, DartNet and the refiner use them as the homography)
  pred  the model finds the board itself (YOLOX cold, DartNet's own BoardNet part)
A detection is matched to a labelled tip in board millimetres under the labelled calibration, so the matching never depends on
the calibration error. The score is then read under the condition's own calibration, which isolates the calibration cost.
"""
import json
import math
import os
import sys

import cv2
import numpy as np
import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import board_labels as bl  # noqa: E402
import board_model as bm  # noqa: E402
import dart_model as dm  # noqa: E402
import eval_phone_fixes as ev  # noqa: E402
import eval_real as er  # noqa: E402
import train_tip_refine as tr  # noqa: E402
from from_captures import labels_path, photos_in  # noqa: E402

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
YOLOX = os.path.join(ROOT, "app", "src", "main", "assets", "dartnet.tflite")
DARTNET = os.path.join(ROOT, "models", "dartnet_v1", "dart_best.pt")
REFINER = os.path.join(ROOT, "models", "tiprefine", "tip_best.pt")
SIZE = 512
TIP_THRESHOLD = 0.4
REJECT_BELOW = 0.4  # the app's min_tip for the refiner
MERGE_MM = 3.0
SYSTEMS = ["yolox", "dart_raw", "dart_ref", "dart_ref_rej"]


def mm_of(h, px):
    return er.apply(h, px) if len(px) else np.zeros((0, 2))


def dedupe(items, mm_key):
    kept = []
    for it in items:
        if all(math.hypot(it[mm_key][0] - k[mm_key][0], it[mm_key][1] - k[mm_key][1]) >= MERGE_MM for k in kept):
            kept.append(it)
    return kept


def dartnet_pass(dn, tm, img, h_gt):
    hgt, wid = img.shape[:2]
    lb = bl.letterbox_matrix(wid, hgt, SIZE)
    canvas = cv2.warpPerspective(img, lb, (SIZE, SIZE), borderValue=(114, 114, 114))
    x = torch.from_numpy(cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float().div(255)[None]
    with torch.no_grad():
        out = dn(x)[0]
    mm, cls = bm.decode(out)
    h_in = bm.fit_homography(mm, cls, SIZE)
    h_pred = None if h_in is None else h_in @ lb  # photo px -> mm
    lb_inv = np.linalg.inv(lb)
    tips = dm.decode_tips(out, TIP_THRESHOLD, SIZE)
    px = np.array([[(lb_inv @ [tx, ty, 1])[0], (lb_inv @ [tx, ty, 1])[1]] for tx, ty, _, _ in tips]).reshape(-1, 2)
    scores = [t[2] for t in tips]
    res = {}
    # raw tips: the pixels do not depend on the calibration
    for cond, h in (("gt", h_gt), ("pred", h_pred)):
        if h is None:
            res[("dart_raw", cond)] = None
            continue
        res[("dart_raw", cond)] = [{"px": p.tolist(), "mm_cal": q.tolist(), "score": s} for p, q, s in zip(px, mm_of(h, px), scores)]
    # refined tips: the refiner window follows the calibration
    for cond, h in (("gt", h_gt), ("pred", h_pred)):
        if h is None:
            res[("dart_ref", cond)] = res[("dart_ref_rej", cond)] = None
            continue
        to_photo = np.linalg.inv(h)
        allr = []
        for p, q, s in zip(px, mm_of(h, px), scores):
            back, logit, _ = ev.refine(tm, img, to_photo, q)
            ppx = er.apply(to_photo, [back])[0]
            allr.append({"px": ppx.tolist(), "mm_cal": [float(back[0]), float(back[1])], "score": s, "logit": logit, "from_px": p.tolist()})
        res[("dart_ref", cond)] = allr
        keep = [r for r in allr if 1 / (1 + math.exp(-r["logit"])) >= REJECT_BELOW]
        res[("dart_ref_rej", cond)] = dedupe(keep, "mm_cal")
    return res, h_pred


def yolox_pass(net, rgb, corners_gt):
    res = {}
    cal = {}
    for cond, hint in (("gt", corners_gt), ("pred", None)):
        corners, darts = er.detect(net, rgb, hint)
        fit = er.complete_corners(corners, hint)
        if fit is None:
            res[("yolox", cond)] = None
            cal[cond] = None
            continue
        to_mm = er.to_mm_matrix(fit)
        mm = mm_of(to_mm, darts)
        res[("yolox", cond)] = [{"px": list(map(float, d)), "mm_cal": m.tolist()} for d, m in zip(darts, mm) if math.hypot(*m) <= er.IGNORE_BEYOND_MM]
        cal[cond] = to_mm
    return res, cal.get("pred")


def run(out_path, sets):
    net = er.Net(YOLOX)
    dn = dm.DartNet()
    dn.load_state_dict(torch.load(DARTNET, map_location="cpu")["model"])
    dn.eval()
    tm = tr.TipRefine()
    tm.load_state_dict(torch.load(REFINER, map_location="cpu")["model"])
    tm.eval()
    records = []
    for name, folder in sets:
        files = [p for p in photos_in(folder) if os.path.exists(labels_path(p))]
        for i, photo in enumerate(files):
            label = json.load(open(labels_path(photo)))
            if label.get("skip") or len(label.get("corners", [])) != 4:
                continue
            bgr = cv2.imread(photo)
            if bgr is None:
                continue
            corners = [tuple(c) for c in label["corners"]]
            h_gt = er.to_mm_matrix(corners)
            truth_px = [list(map(float, d)) for d in label["darts"]]
            truth_mm = mm_of(h_gt, truth_px)
            rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
            rec = {"set": name, "photo": photo, "size": list(bgr.shape[:2]), "corners": [list(c) for c in corners],
                   "truth_px": truth_px, "truth_mm": truth_mm.tolist(), "systems": {}, "cal": {}}
            dres, h_pred = dartnet_pass(dn, tm, bgr, h_gt)
            yres, y_pred = yolox_pass(net, rgb, corners)
            for key, v in {**dres, **yres}.items():
                rec["systems"][key[0] + "/" + key[1]] = v
            # oracle: labelled tips + the model's own calibration (calibration error alone)
            for tag, h in (("dartnet_cal", h_pred), ("yolox_cal", y_pred)):
                if h is None:
                    rec["cal"][tag] = None
                else:
                    rec["cal"][tag] = mm_of(h, truth_px).tolist()
            records.append(rec)
            if i % 50 == 0:
                print(name, i, "/", len(files), flush=True)
    os.makedirs(os.path.dirname(out_path) or ".", exist_ok=True)
    json.dump(records, open(out_path, "w"))
    print("saved", len(records), "photos to", out_path)


# ---- summary ----------------------------------------------------------------------------------------

GOOD_MM, LOC_MM = 3.0, 8.0


def analyse(rec, system, cond):
    """Match found to truth under the labelled calibration; returns the facts per truth and per found tip, or None if the system failed."""
    found = rec["systems"].get(f"{system}/{cond}")
    truth_mm = np.array(rec["truth_mm"]).reshape(-1, 2)
    if found is None:
        return None
    h_gt = er.to_mm_matrix([tuple(c) for c in rec["corners"]])
    found_mm_gt = mm_of(h_gt, [f["px"] for f in found])
    matches, missed, extra = er.compare(truth_mm, found_mm_gt)
    return {"found": found, "found_mm_gt": found_mm_gt, "truth_mm": truth_mm, "matches": matches, "missed": missed, "extra": extra}


def body_hint(rec, truth_index, found_px):
    """(mm of dart height along the board-normal axis, perpendicular share) of a found point relative to a labelled tip; a coarse hint only."""
    h_gt = er.to_mm_matrix([tuple(c) for c in rec["corners"]])
    height, width = rec["size"]
    t = rec["truth_px"][truth_index]
    axis = er.axis_at(np.linalg.inv(h_gt), t, width, height)
    if axis is None:
        return None
    (ax, ay), per10 = axis
    vx, vy = found_px[0] - t[0], found_px[1] - t[1]
    along = vx * ax + vy * ay
    perp = abs(vx * ay - vy * ax)
    return along / per10 * 10.0, perp / max(abs(along), 1e-6)


def classify(rec, a):
    """Automatic buckets; the visual review decides the real cause."""
    out = {"good": 0, "loc": 0, "displaced": 0, "extra_dup": 0, "extra_near_body": 0, "extra_isolated": 0, "missed": len(a["missed"])}
    truth_mm, fm = a["truth_mm"], a["found_mm_gt"]
    matched_truth = {i for i, _, _ in a["matches"]}
    for i, j, e in a["matches"]:
        out["good" if e <= GOOD_MM else "loc" if e <= LOC_MM else "displaced"] += 1
    for j in a["extra"]:
        if not len(truth_mm):
            out["extra_isolated"] += 1
            continue
        d = [math.hypot(*(fm[j] - t)) for t in truth_mm]
        k = int(np.argmin(d))
        hint = body_hint(rec, k, a["found"][j]["px"])
        if d[k] <= 25 and k in matched_truth:
            near_body = hint is not None and hint[0] > 8 and hint[1] < 0.6
            out["extra_near_body" if near_body else "extra_dup"] += 1
        else:
            out["extra_isolated"] += 1
    return out


def summary(path):
    records = json.load(open(path))
    sets = sorted({r["set"] for r in records})
    for s in sets:
        recs = [r for r in records if r["set"] == s]
        n_truth = sum(len(r["truth_px"]) for r in recs)
        print(f"\n=== {s}: {len(recs)} photos, {n_truth} labelled darts ===")
        head = "%-22s %6s %7s %7s %6s %6s %6s %6s %6s %7s %7s %6s %6s %6s" % (
            "system/cal", "score%", "recall", "prec", "missed", "extra", "dup", "body?", "isol", "good", "loc", "disp", "med", "p95")
        print(head)
        for system in SYSTEMS:
            for cond in ("gt", "pred"):
                if system == "dart_raw" and False:
                    continue
                tot = {k: 0 for k in ["good", "loc", "displaced", "extra_dup", "extra_near_body", "extra_isolated", "missed"]}
                errs, right, found_n, matched_n, cal_fail = [], 0, 0, 0, 0
                for r in recs:
                    a = analyse(r, system, cond)
                    if a is None:
                        tot["missed"] += len(r["truth_px"])
                        cal_fail += 1
                        continue
                    c = classify(r, a)
                    for k in tot:
                        tot[k] += c[k]
                    found_n += len(a["found"])
                    matched_n += len(a["matches"])
                    for i, j, e in a["matches"]:
                        errs.append(e)
                        right += er.score_of(*a["truth_mm"][i]) == er.score_of(*a["found"][j]["mm_cal"])
                e = np.array(errs) if errs else np.array([np.nan])
                extra = found_n - matched_n
                print("%-22s %5.1f%% %6.1f%% %6.1f%% %6d %6d %6d %6d %6d %7d %7d %6d %6.2f %6.2f  (system failed on %d photos)" % (
                    f"{system}/{cond}", 100 * right / n_truth, 100 * matched_n / n_truth, 100 * matched_n / max(found_n, 1), tot["missed"], extra,
                    tot["extra_dup"], tot["extra_near_body"], tot["extra_isolated"], tot["good"], tot["loc"], tot["displaced"], np.median(e), np.percentile(e, 95), cal_fail))
        # calibration alone: labelled tips read under the model's own calibration
        print("calibration alone (labelled tips, model's own calibration):")
        for tag in ("dartnet_cal", "yolox_cal"):
            ok = wrong = fail = 0
            shift = []
            for r in recs:
                cal = r["cal"].get(tag)
                if cal is None:
                    fail += len(r["truth_px"])
                    continue
                for t, c in zip(r["truth_mm"], cal):
                    ok += er.score_of(*t) == er.score_of(*c)
                    wrong += er.score_of(*t) != er.score_of(*c)
                    shift.append(math.hypot(t[0] - c[0], t[1] - c[1]))
            sh = np.array(shift) if shift else np.array([np.nan])
            print(f"  {tag:12s} right {ok}  wrong {wrong}  no calibration {fail}  shift median {np.median(sh):.2f} mm  p95 {np.percentile(sh, 95):.2f} mm")


def missed_sets(rec, cond="gt"):
    """For every labelled tip: which systems found it (matched within MATCH_MM), and whether another label is close by."""
    truth_mm = np.array(rec["truth_mm"]).reshape(-1, 2)
    found_by = [set() for _ in truth_mm]
    for system in SYSTEMS:
        a = analyse(rec, system, cond)
        if a is None:
            continue
        for i, j, e in a["matches"]:
            found_by[i].add(system)
    out = []
    for i, t in enumerate(truth_mm):
        gap = min((math.hypot(*(t - u)) for k, u in enumerate(truth_mm) if k != i), default=1e9)
        out.append((found_by[i], gap))
    return out


def breakdown(path, cond="gt"):
    records = json.load(open(path))
    for s in sorted({r["set"] for r in records}):
        recs = [r for r in records if r["set"] == s]
        rows = [x for r in recs for x in missed_sets(r, cond)]
        print(f"\n=== {s} ({cond} calibration): {len(rows)} labelled tips; who finds them ===")
        for system in ("yolox", "dart_raw", "dart_ref"):
            miss = [x for x in rows if system not in x[0]]
            only = [x for x in miss if any(o in x[0] for o in ("yolox", "dart_raw", "dart_ref") if o != system)]
            close = [x for x in miss if x[1] < 40]
            print(f"  {system:9s} misses {len(miss):4d}: another system finds it {len(only):4d}, nobody does {len(miss) - len(only):4d}, a second label within 40 mm {len(close):4d}")
        none = [x for x in rows if not (x[0] & {"yolox", "dart_raw", "dart_ref"})]
        print(f"  missed by all three: {len(none)} ({100 * len(none) / len(rows):.1f}%), of which a second label within 40 mm: {sum(x[1] < 40 for x in none)}")
        either = [x for x in rows if x[0] & {"yolox", "dart_ref"}]
        print(f"  found by YOLOX or DartNet+refiner (oracle union): {100 * len(either) / len(rows):.1f}%")
        sizes = [len(r["truth_px"]) for r in recs]
        print(f"  darts per photo: mean {np.mean(sizes):.2f}; photos with 1 dart: {sum(x == 1 for x in sizes)}; 3 darts: {sum(x >= 3 for x in sizes)}")


if __name__ == "__main__":
    if sys.argv[1] == "breakdown":
        breakdown(sys.argv[2])
    elif sys.argv[1] == "run":
        run(sys.argv[2], [tuple(a.split("=", 1)) for a in sys.argv[3:]])
    else:
        summary(sys.argv[2])
