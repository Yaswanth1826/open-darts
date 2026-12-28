"""Evaluate different point visibility assumptions on exactly the same arrivals.

For simulated deeper insertion, derive the synthetic image using a ray measured
at the label. The network receives the whole pair and no labels, crops or rays.
Keep unmodified negatives in the denominator. Report ambiguous ray cases.
"""
import argparse
import json
from pathlib import Path

import cv2
import numpy as np
import torch

from eval_contact_mask import obscure_contact
from eval_shaft import mm, metrics, predict
from shaft_depth import insert_deeper
from shaft_detect import load_net
from train_shaft import shaft_direction


def depth_examples(frames, records):
    ambiguous = 0
    for i, record in enumerate(records):
        point = record["target"]
        pair = frames[i]
        yield i, 0, point, pair
        if point is None:
            continue
        hidden = obscure_contact(*pair, mm(point), 10)
        yield i, 10, point, np.stack((pair[0], hidden))
        # Derive a proxy axis on the original only. Avoid copying and blurring
        # the full image during training. Here we retain full-size input.
        axis = shaft_direction(pair, point)
        if not axis.any():
            ambiguous += 1
        deep = insert_deeper(pair, point, axis, 10)
        yield i, -10, point, np.stack((pair[0], deep))
    print("uncertain axes kept unchanged", ambiguous)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    torch.set_num_threads(3)
    records = json.loads((args.data / "val.json").read_text())
    frames = np.load(args.data / "val.npy", mmap_mode="r")
    if any("path" in r for r in records):
        parser.error("Use original reviewed pairs for synthetic tests")
    rows = predict(load_net(args.checkpoint), depth_examples(frames, records))
    with args.out.open("x") as f:
        json.dump(rows, f)
    print("0 original, 10 masked, -10 deeper")
    for threshold in (8, 10, 12):
        print(threshold, metrics(rows, "combined", threshold))
