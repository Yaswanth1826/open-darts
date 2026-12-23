"""Evaluate DartNet end to end, with no calibration: python training/eval_dart.py models/dartnet/dart_best.pt [--n 150] [--move 1] [--occlude 0]

Per validation photo the network finds the board (homography fitted to its position map) and the dart tips; every tip is scored
through that homography. Real tips come from the reviewed labels (plus synthetic darts when --occlude 1).
    recall / precision   tips found / false tips (a found tip is right if it is within TOL_MM of a true tip on the board)
    tip_err_mm           median board-plane error of the found tips
    score_ok             share of true tips that were found AND got the right S/D/T + number (the number that matters)
"""
import argparse
import os
import sys

import numpy as np
import torch
from torch.utils.data import DataLoader

sys.path.insert(0, os.path.dirname(__file__))
import board_data  # noqa: E402
import board_labels as bl  # noqa: E402
import board_model as bm  # noqa: E402
import dart_data  # noqa: E402
import dart_model as dm  # noqa: E402
import sections  # noqa: E402

TOL_MM = 7.0


def evaluate(model, items, size=512, move=1.0, device="cpu", batch=8, seed=123, occlude=0.0, thresh=0.4):
    data = dart_data.DartData(items, size, train=False, strength=move, seed=seed, occlude=occlude)
    model.eval()
    tp = fp = fn = ok = 0
    errs = []
    with torch.no_grad():
        for b in DataLoader(data, batch_size=batch, shuffle=False):
            out = model(b["image"].to(device)).float().cpu()
            for k in range(len(out)):
                to_mm = b["to_mm"][k].double().numpy()
                true_px = b["tips_px"][k].numpy()
                true_px = true_px[true_px[:, 0] > -1e3]
                true_mm = bl.apply(to_mm, true_px)[0] if len(true_px) else np.zeros((0, 2))
                found = dm.decode_tips(out[k], thresh, size)
                mm_pred, cls_pred = bm.decode(out[k])
                h = bm.fit_homography(mm_pred, cls_pred, size)
                used = set()
                for x, y, _, _ in found:
                    gt_mm = bl.apply(to_mm, [[x, y]])[0][0]
                    d = np.hypot(*(true_mm - gt_mm).T) if len(true_mm) else np.array([])
                    j = int(np.argmin(d)) if len(d) else -1
                    if j >= 0 and d[j] <= TOL_MM and j not in used:
                        used.add(j)
                        tp += 1
                        errs.append(d[j])
                        if h is not None:
                            pm = bl.apply(h, [[x, y]])[0][0]
                            want = sections.class_of_mm(np.array([true_mm[j][0]]), np.array([true_mm[j][1]]))[0]
                            got = sections.class_of_mm(np.array([pm[0]]), np.array([pm[1]]))[0]
                            ok += int(want == got)
                    else:
                        fp += 1
                fn += len(true_mm) - len(used)
    total = tp + fn
    return {"tips": total, "recall": round(tp / max(total, 1), 4), "precision": round(tp / max(tp + fp, 1), 4),
            "tip_err_mm": round(float(np.median(errs)) if errs else float("nan"), 2), "score_ok": round(ok / max(total, 1), 4)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ckpt")
    ap.add_argument("--n", type=int, default=150)
    ap.add_argument("--move", type=float, default=1.0)
    ap.add_argument("--occlude", type=float, default=0.0)
    ap.add_argument("--thresh", type=float, default=0.4)
    ap.add_argument("--size", type=int, default=512)
    ap.add_argument("--manifest", default="v1", choices=["v1", "v2"])
    a = ap.parse_args()
    m = board_data.manifest_v2() if a.manifest == "v2" else board_data.manifest()
    items = m["val"][:a.n] + (m["new_val"][:a.n] if a.manifest == "v2" else [])
    model = dm.DartNet()
    model.load_state_dict(torch.load(a.ckpt, map_location="cpu")["model"])
    print(evaluate(model, items, a.size, a.move, "cpu", occlude=a.occlude, thresh=a.thresh))


if __name__ == "__main__":
    main()
