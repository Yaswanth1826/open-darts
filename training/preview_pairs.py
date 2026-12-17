"""Draws training samples exactly as the trainer sees them, so the labels can be checked by eye:
before | after | section map over the after view | new-dart target.

    python training\\preview_pairs.py models\\pairs\\train.jsonl --out models\\pairs\\preview -n 12 [--jitter 3] [--synthetic]

--jitter drifts the estimated corners by about that many mm (as a drifted lock would) while the section map follows the true
corners; the wires in the map should stay on the wires in the picture. --synthetic only shows DeepDarts pairs, which are
warped to a side view (and sometimes a different side view for before and after, like a moved camera).
"""
import argparse
import json
import os
import random

import cv2
import numpy as np

from section_data import PairDataset


def colour_map(ring, sector):
    hue = (np.maximum(sector, 0) * 9 % 180).astype(np.uint8)
    sat = np.where(ring == 4, 255, np.where(ring == 6, 160, 90)).astype(np.uint8)
    val = np.select([ring == 3, ring == 4, ring == 5], [120, 255, 200], default=255).astype(np.uint8)
    out = cv2.cvtColor(np.stack([hue, sat, val], -1), cv2.COLOR_HSV2BGR)
    out[ring == 0] = 0
    out[ring == 1] = (0, 0, 255)
    out[ring == 2] = (0, 200, 0)
    return out


def render(dataset, index):
    (x, ring, sector, heat), meta = dataset[index]
    size = dataset.size
    to_bgr = lambda t: cv2.cvtColor((t.numpy().transpose(1, 2, 0) * 255).astype(np.uint8), cv2.COLOR_RGB2BGR)
    before, after = to_bgr(x[:3]), to_bgr(x[3:])
    up = lambda m, mode=cv2.INTER_NEAREST: cv2.resize(m, (size, size), interpolation=mode)
    overlay = cv2.addWeighted(after, 0.55, up(colour_map(ring.numpy(), sector.numpy())), 0.45, 0)
    target = after.copy()
    target[..., 2] = np.clip(target[..., 2] + up(heat[0].numpy(), cv2.INTER_LINEAR) * 255, 0, 255).astype(np.uint8)
    scale = size / dataset.out
    for cx, cy in meta["present"]:
        cv2.circle(overlay, (int(cx * scale), int(cy * scale)), 4, (255, 255, 255), 1)
    for cx, cy in meta["new"]:
        cv2.circle(overlay, (int(cx * scale), int(cy * scale)), 7, (0, 255, 255), 1)
    cv2.putText(target, " ".join(meta["new_truth"]) or "no new dart", (8, 24), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 255, 255), 2)
    cv2.putText(target, meta["kind"], (8, size - 10), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1)
    return np.hstack([before, after, overlay, target])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest")
    parser.add_argument("--out", default="models/pairs/preview")
    parser.add_argument("-n", type=int, default=12)
    parser.add_argument("--size", type=int, default=384)
    parser.add_argument("--jitter", type=float, default=0.0)
    parser.add_argument("--only-new", action="store_true", help="only pairs that have a new dart")
    parser.add_argument("--synthetic", action="store_true", help="only DeepDarts pairs")
    parser.add_argument("--seed", type=int, default=1)
    args = parser.parse_args()
    dataset = PairDataset(args.manifest, ".", args.size, True, args.jitter)
    keep = [i for i, s in enumerate(dataset.samples)
            if (not args.only_new or s["new"]) and (not args.synthetic or s.get("synthetic"))]
    random.seed(args.seed)
    os.makedirs(args.out, exist_ok=True)
    chosen = random.sample(keep, min(args.n, len(keep)))
    for k, i in enumerate(chosen):
        cv2.imwrite(os.path.join(args.out, "%02d.jpg" % k), render(dataset, i), [cv2.IMWRITE_JPEG_QUALITY, 85])
    print("wrote", len(chosen), "previews to", args.out)


if __name__ == "__main__":
    main()
