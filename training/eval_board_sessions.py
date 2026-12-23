"""Evaluate BoardNet on sessions it never trained on, one folder at a time.

    python training/eval_board_sessions.py models/boardnet_gpu/board_best.pt [--size 512] [--folders Training201226-1 ...]

Default folders are the 2026-12-20/21 sessions (other boards, other camera positions) and Holdout2. Photos are used as they are
(no synthetic camera move), so the numbers are what a new setup would get. Each row: photos, fit failures, median / p90 error in
mm of the self-calibration, and section accuracy through geometry and through the class head. Use --worst N to list the photos
with the lowest geometry accuracy (label errors show up here).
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
import eval_board  # noqa: E402
import sections  # noqa: E402

ROOT = board_data.ROOT
DEFAULT = ["Training201226-1", "Training201226-2", "Training201226-3", "Training201226-4", "Training201226-5",
           "Training201226-5-train", "Training211226", "Holdout2"]


def folder_items(name):
    base = os.path.join(ROOT, "Screenshots", name)
    inner = os.path.join(base, "Training")
    return board_data.scan(inner if os.path.isdir(inner) else base)


def per_photo(model, items, size, device):
    out = []
    for item in items:
        r = eval_board.evaluate(model, [item], size, 0.0, device, batch=1)
        out.append((r["section_geometry"], r["section_head"], r["err_mm_median"], item["photo"]))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("checkpoint")
    ap.add_argument("--size", type=int, default=512)
    ap.add_argument("--folders", nargs="*", default=DEFAULT)
    ap.add_argument("--worst", type=int, default=0)
    ap.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    a = ap.parse_args()
    model = eval_board.load(a.checkpoint, a.device)
    worst = []
    for name in a.folders:
        items = folder_items(name)
        if not items:
            continue
        r = eval_board.evaluate(model, items, a.size, 0.0, a.device)
        print("%-24s photos %4d  fit_failed %2d  err_mm median %.2f p90 %.2f  section geo %.3f head %.3f" % (
            name, r["photos"], r["fit_failed"], r["err_mm_median"], r["err_mm_p90"], r["section_geometry"], r["section_head"]), flush=True)
        if a.worst:
            worst += per_photo(model, items, a.size, a.device)
    if a.worst:
        print("\nlowest geometry accuracy:")
        for g, h, e, p in sorted(worst)[:a.worst]:
            print("  geo %.3f head %.3f err %.1f mm  %s" % (g, h, e, os.path.relpath(p, ROOT)))


if __name__ == "__main__":
    main()
