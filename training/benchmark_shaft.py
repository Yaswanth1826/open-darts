"""Time the optional local shaft correction on identical known candidates.

Uses saved single-frame positions from eval_shaft_fusion.py. The temporal model
sees neither target coordinates nor label-generated candidates. No proposal means
a full-board search. Timings exclude board tracking and single-frame inference.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import time

import cv2
import numpy as np
import torch

from eval_shaft import mm, metrics, trials
from eval_shaft_fusion import select
from shaft_data import pixel
from shaft_detect import estimate, load_net


def benchmark(net, frames, records, earlier, cropped):
    by_key = {(r["i"], r["radius"]): r for r in earlier}
    costs = {"crop": [], "full": []}
    results = []
    # Exercise both tensor sizes before measuring batch-one inference.
    estimate(net, frames[0])
    estimate(net, frames[0], (320, 320))
    for i, radius, point, pair in trials(frames, records, (0, 10)):
        prev = by_key[i, radius]
        if prev["point"] != point:
            raise ValueError("Results refer to another split")
        mark = prev["direct"]
        xy = mark["xy"] if mark and cropped else None
        start = time.perf_counter()
        hit = estimate(net, pair, xy)
        costs["crop" if xy is not None else "full"].append((time.perf_counter() - start) * 1000)
        # Direct proposals have already passed the confidence and visit checks.
        marks = [(1., *mm(mark["xy"]))] if mark else []
        _, combined, decision = select(records[i]["old"], marks, hit)
        result = dict(xy=pixel(combined).tolist(), support=1.) if combined is not None else None
        results.append(dict(point=point, radius=radius, i=i, prediction=result, decision=decision))
    for name, times in costs.items():
        if times:
            print(name, len(times), "ms p50/p90", np.round(np.percentile(times, [50, 90]), 2))
    print(Counter(r["decision"] for r in results))
    print(metrics(results, "prediction", .5))
    return results


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("predictions", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    torch.set_num_threads(3)
    records = json.loads((args.data / "val.json").read_text())
    frames = np.load(args.data / "val.npy", mmap_mode="r")
    earlier = json.loads(args.predictions.read_text())
    model = load_net(args.checkpoint)
    data = {}
    for mode in ("full", "local"):
        print(mode, flush=True)
        data[mode] = benchmark(model, frames, records, earlier, mode == "local")
    with args.out.open("x") as f:
        json.dump(data, f)
