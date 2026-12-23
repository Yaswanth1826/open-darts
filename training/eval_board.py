"""Evaluate BoardNet: python training/eval_board.py models/boardnet/board_best.pt [--n 200] [--size 512]

For every validation photo (Screenshots/Holdout, never trained on) the network sees the frame, a homography is fitted to its
position map (no corner clicks), and every board cell is scored:
    err_mm      median / 90th percentile distance between the position the fitted calibration gives and the true position
    section     share of board cells (within the 170 mm double edge) whose section (S/D/T + number) comes out right
    class head  the same for the network's own class map (no geometry at all)
    fit failed  photos where no homography could be fitted
Run with --move 0 (the photo as it is), 1 (random rotation, zoom, shift, keystone, colours: a camera nobody calibrated)
and higher for a harsher test.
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
import sections  # noqa: E402


def evaluate(model, items, size=512, move=1.0, device="cpu", batch=8, workers=0, seed=123, occlude=0.0):
    data = board_data.BoardData(items, size, train=False, strength=move, seed=seed, occlude=occlude)
    loader = DataLoader(data, batch_size=batch, shuffle=False, num_workers=workers)
    model.eval()
    errs, sec_geo, sec_head, photos, fails = [], [], [], 0, 0
    with torch.no_grad():
        for b in loader:
            out = model(b["image"].to(device)).float().cpu()
            for k in range(len(out)):
                photos += 1
                mm_true = b["mm"][k].numpy() * bl.MM_SCALE
                valid = b["valid"][k].numpy()
                r = np.hypot(mm_true[0], mm_true[1])
                inside = valid & (r <= sections.BOARD_MM)
                if not inside.any():
                    continue
                mm_pred, cls_pred = bm.decode(out[k])
                h = bm.fit_homography(mm_pred, cls_pred, size)
                cls_true = b["cls"][k].numpy()
                sec_head.append(float((cls_pred[inside] == cls_true[inside]).mean()))
                if h is None:
                    fails += 1
                    sec_geo.append(0.0)
                    continue
                g = mm_true.shape[-1]
                ys, xs = np.nonzero(inside)
                pts = np.stack([(xs + 0.5) * size / g, (ys + 0.5) * size / g], 1)
                pred, _ = bl.apply(h, pts)
                true = mm_true[:, ys, xs].T
                errs.append(np.hypot(*(pred - true).T))
                got = sections.class_of_mm(pred[:, 0], pred[:, 1])
                sec_geo.append(float((got == cls_true[ys, xs]).mean()))
    e = np.concatenate(errs) if errs else np.full(1, np.nan)
    return {"photos": photos, "fit_failed": fails, "err_mm_median": float(np.median(e)), "err_mm_p90": float(np.percentile(e, 90)),
            "section_geometry": float(np.mean(sec_geo)) if sec_geo else 0.0, "section_head": float(np.mean(sec_head)) if sec_head else 0.0}


def load(path, device="cpu"):
    ck = torch.load(path, map_location=device)
    model = bm.BoardNet()
    model.load_state_dict(ck["model"] if "model" in ck else ck)
    return model.to(device)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("checkpoint")
    ap.add_argument("--n", type=int, default=200)
    ap.add_argument("--size", type=int, default=512)
    ap.add_argument("--move", type=float, nargs="*", default=[0.0, 1.0])
    ap.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    a = ap.parse_args()
    model = load(a.checkpoint, a.device)
    items = board_data.manifest()["val"][:a.n]
    for m in a.move:
        r = evaluate(model, items, a.size, m, a.device)
        print("move %.1f: %s" % (m, ", ".join("%s %s" % (k, ("%.3f" % v) if isinstance(v, float) else v) for k, v in r.items())))


if __name__ == "__main__":
    main()
