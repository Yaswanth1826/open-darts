"""Step 0, part 2: for labelled tips that were missed, how close was the model to finding them? And recall by AnyDarts subset.

    python step0_confidence.py RESULTS.json SET
Inference only. Not a threshold study: it only says whether a miss is "almost found" (confidence just under the threshold) or "no response".
"""
import json
import math
import os
import re
import sys

import cv2
import numpy as np
import torch

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import board_labels as bl  # noqa: E402
import dart_model as dm  # noqa: E402
import eval_real as er  # noqa: E402
import step0_failure_analysis as s0  # noqa: E402

BANDS = [0, 0.02, 0.05, 0.1, 0.2, 0.4, 1.01]


def band_table(name, values, threshold):
    hist, _ = np.histogram(values, BANDS)
    print(f"  {name} (threshold {threshold}): " + "  ".join(f"[{BANDS[i]:.2f},{min(BANDS[i + 1], 1):.2f}) {hist[i]}" for i in range(len(hist))))


def main():
    path, name = sys.argv[1:3]
    records = [r for r in json.load(open(path)) if r["set"] == name]
    net = er.Net(s0.YOLOX)
    dn = dm.DartNet()
    dn.load_state_dict(torch.load(s0.DARTNET, map_location="cpu")["model"])
    dn.eval()
    dart_best, yolo_best, miss_all_dart, miss_all_yolo = [], [], [], []
    subset = {}
    for r in records:
        bgr = cv2.imread(r["photo"])
        rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
        h_gt = er.to_mm_matrix([tuple(c) for c in r["corners"]])
        truth_mm = np.array(r["truth_mm"]).reshape(-1, 2)
        hgt, wid = bgr.shape[:2]
        # DartNet: strongest tip probability within 15 mm of each labelled tip
        lb = bl.letterbox_matrix(wid, hgt, 512)
        canvas = cv2.warpPerspective(bgr, lb, (512, 512), borderValue=(114, 114, 114))
        x = torch.from_numpy(cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float().div(255)[None]
        with torch.no_grad():
            p = torch.sigmoid(dn(x)[0][dm.TIP]).numpy()
        inv = np.linalg.inv(h_gt)
        # YOLOX at a low floor on the board flattened with the labelled corners
        flat_to_frame = cv2.getPerspectiveTransform(er.flat_corners(), np.float32(r["corners"]))
        flat = cv2.warpPerspective(rgb, flat_to_frame, (er.SIZE, er.SIZE), flags=cv2.WARP_INVERSE_MAP | cv2.INTER_LINEAR, borderValue=(er.PAD,) * 3)
        marks = []
        for c, s, mx, my in net.run(flat, min_score=0.02):
            if c == 0:
                v = flat_to_frame @ np.array([mx, my, 1.0])
                marks.append((s, v[:2] / v[2]))
        mark_mm = er.apply(h_gt, [m[1] for m in marks]) if marks else np.zeros((0, 2))
        base = re.sub(r"\d+$", "", os.path.splitext(os.path.basename(r["photo"]))[0]).rstrip("_-")
        found_dart = {i for i, _, _ in (s0.analyse(r, "dart_ref", "gt") or {"matches": []})["matches"]}
        found_yolo = {i for i, _, _ in (s0.analyse(r, "yolox", "gt") or {"matches": []})["matches"]}
        for i, t in enumerate(truth_mm):
            # a 15 mm circle around the tip, in letterbox cells
            ring = [er.apply(inv, [[t[0] + 15 * math.cos(a), t[1] + 15 * math.sin(a)]])[0] for a in np.linspace(0, 6.28, 8, endpoint=False)]
            tp = r["truth_px"][i]
            rad = max(math.hypot(q[0] - tp[0], q[1] - tp[1]) for q in ring) * lb[0, 0] / 4
            cx, cy = (lb @ [tp[0], tp[1], 1])[:2] / 4
            y0, y1, x0, x1 = int(max(cy - rad, 0)), int(min(cy + rad + 1, p.shape[0])), int(max(cx - rad, 0)), int(min(cx + rad + 1, p.shape[1]))
            dscore = float(p[y0:y1, x0:x1].max()) if y1 > y0 and x1 > x0 else 0.0
            near = [m[0] for m, q in zip(marks, mark_mm) if math.hypot(*(q - t)) <= 15] if len(marks) else []
            yscore = float(max(near)) if near else 0.0
            dart_best.append(dscore)
            yolo_best.append(yscore)
            if i not in found_dart:
                miss_all_dart.append(dscore)
            if i not in found_yolo:
                miss_all_yolo.append(yscore)
            tally = subset.setdefault(base, [0, 0, 0])
            tally[0] += 1
            tally[1] += i in found_yolo
            tally[2] += i in found_dart
    print(f"{name}: strongest response within 15 mm of the labelled tip, for the tips each system MISSED")
    band_table("DartNet tip probability, missed tips", miss_all_dart, dm and s0.TIP_THRESHOLD)
    band_table("YOLOX dart score, missed tips", miss_all_yolo, er.DART_SCORE)
    print(f"  missed tips with response < 0.1: DartNet {np.mean(np.array(miss_all_dart) < 0.1):.0%}, YOLOX {np.mean(np.array(miss_all_yolo) < 0.1):.0%}")
    print("recall by photo subset (labelled / YOLOX found / DartNet+refiner found):")
    for k, (n, y, d) in sorted(subset.items(), key=lambda kv: -kv[1][0]):
        print(f"  {k:28s} {n:4d}  {y / n:5.0%}  {d / n:5.0%}")


if __name__ == "__main__":
    main()
