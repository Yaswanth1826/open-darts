"""Audit consecutive debug photos for motion recovery and shaft predictions.

These are sparse image pairs, often with no throw or multiple throws in between.
The most recent recorded pose is for comparison only. No correction coordinates
are used as labels and no predictions are written back to the phone photos.
"""
import argparse
from collections import Counter
import json
from pathlib import Path

import cv2
import numpy as np
import torch

from contact_motion import SwingReference
from eval_real import score_of
from eval_shaft import mm
from eval_swing import flat
from from_captures import load_meta
from shaft_detect import estimate, load_net


def compare(model, previous, current, previous_pose, recorded_pose):
    reference = SwingReference(previous, previous_pose)
    tracked_pose = reference.track(current)
    before = flat(previous, previous_pose)

    def predict(pose):
        if pose is None:
            return None
        pair = np.stack([before, flat(current, pose)])
        result = estimate(model, pair)
        if result is not None:
            result["score"] = score_of(*mm(result["xy"]))
        return result

    return dict(tracking=reference.path, tracked=predict(tracked_pose), recorded=predict(recorded_pose))


def audit(folder, model, limit):
    previous = None
    for i, path in enumerate(sorted(folder.glob("*.jpg"))):
        if limit is not None and i >= limit:
            break
        meta = load_meta(path)
        if not meta or len(meta.get("corners") or []) != 4 or None in meta["corners"]:
            previous = None
            continue
        current = cv2.imread(str(path), cv2.IMREAD_GRAYSCALE)
        if current is None:
            previous = None
            continue
        if previous is not None:
            prior, old, pose = previous
            result = compare(model, old, current, pose, meta["corners"])
            yield dict(before=prior, after=path.name, **result)
        previous = path.name, current, meta["corners"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--limit", type=int)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    torch.set_num_threads(3)
    records = list(audit(args.folder, load_net(args.checkpoint), args.limit))
    if not records:
        parser.error("No adjacent photos with recorded poses")
    with args.out.open("x") as f:
        json.dump(records, f)
    print(Counter(r["tracking"] for r in records))
