"""Measure temporal localization on full validation boards, with and without contact evidence."""
import argparse
import json
from pathlib import Path
import time

import cv2
import numpy as np
import torch

from eval_contact_mask import RADII, obscure_contact
from eval_real import score_of
from shaft_data import PPM, SIDE
from shaft_detect import decode, infer, load_net


def mm(xy):
    return (np.asarray(xy) - SIDE / 2) / PPM


def trials(images, records, radii=RADII):
    for i, row in enumerate(records):
        point = row["target"]
        for radius in radii if point is not None else (0,):
            if row.get("path") == "lost":
                yield i, radius, point, None
                continue
            pair = images[i].copy()
            if radius:
                pair[1] = obscure_contact(*pair, mm(point), radius)
            yield i, radius, point, pair


def predict(net, examples, batch=8):
    outputs = []
    pending = []

    def run():
        frames = np.stack([r[-1] for r in pending])
        start = time.perf_counter()
        predictions = infer(net, frames)
        elapsed = (time.perf_counter() - start) * 1000 / len(frames)
        for out, (i, radius, point, _) in zip(predictions, pending):
            outputs.append(dict(i=i, radius=radius, point=point, ms=elapsed,
                                combined=decode(out), tip=decode(out, 0.)))
        pending.clear()

    for example in examples:
        if example[-1] is None:
            i, radius, point, _ = example
            if pending:
                run()
            outputs.append(dict(i=i, radius=radius, point=point, ms=None,
                                combined=None, tip=None, lost=True))
            continue
        pending.append(example)
        if len(pending) == batch:
            run()
    if pending:
        run()
    return outputs


def metrics(rows, key, threshold):
    false = negatives = 0
    results = {}
    for row in rows:
        hit = row[key]
        found = hit is not None and hit["support"] >= threshold
        if row["point"] is None:
            negatives += 1
            false += found
            continue
        result = results.setdefault(row["radius"], dict(correct=0, wrong=0, missed=0, errors=[]))
        if not found:
            result["missed"] += 1
            continue
        predicted, actual = mm(hit["xy"]), mm(row["point"])
        result["errors"].append(np.linalg.norm(predicted - actual))
        result["correct" if score_of(*predicted) == score_of(*actual) else "wrong"] += 1
    for result in results.values():
        errors = result.pop("errors")
        result["median_mm"] = round(float(np.median(errors)), 2) if errors else None
    return dict(false=false, negatives=negatives, results=results)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--threads", type=int, default=3)
    parser.add_argument("--original-only", action="store_true", help="No synthetic masking on raw motion replays")
    args = parser.parse_args()
    cv2.setNumThreads(1)
    torch.set_num_threads(args.threads)
    frames = np.load(args.data / "val.npy", mmap_mode="r")
    records = json.loads((args.data / "val.json").read_text())
    rows = predict(load_net(args.checkpoint), trials(frames, records, (0,) if args.original_only else RADII))
    with args.out.open("x") as f:
        json.dump(rows, f)
    for cutoff in (4, 8, 10, 12):
        print(cutoff, metrics(rows, "combined", cutoff))
