"""Mine full-board false peaks from training pairs only. No validation labels or frames."""
import argparse
from pathlib import Path
import random
import zipfile

import cv2
import numpy as np
import torch

from contact_pairs import ADD, pairs
from shaft_data import CROP, SIDE, read
from shaft_detect import decode, infer, load_net


def mine(net, source, output, limit):
    rows = [r for r in pairs(source, "train") if r[2] != ADD]
    rows = sorted(random.Random(61).sample(rows, min(len(rows), limit)))
    crops = []
    for i in range(0, len(rows), 8):
        batch = rows[i:i+8]
        images = np.stack([[read(source, ref), read(source, name)] for ref, name, *_ in batch])
        for pair, out in zip(images, infer(net, images)):
            peak = decode(out)
            if peak is None or peak["support"] < 3:
                continue
            x, y = np.clip(np.round(peak["xy"]).astype(int) - CROP//2, 0, SIDE-CROP)
            crops.append(pair[:, y:y+CROP, x:x+CROP].copy())
        if i % 400 == 0:
            print("pairs", i, "retained", len(crops), flush=True)
    if not crops:
        raise ValueError("No false peaks")
    with output.open("xb") as f:
        np.save(f, np.stack(crops))
    print("retained", len(crops), "/", len(rows))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--archive", type=Path, default=Path("training/my_photos_all.zip"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--limit", type=int, default=2400)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    torch.set_num_threads(4)
    with zipfile.ZipFile(args.archive) as source:
        mine(load_net(args.checkpoint), source, args.output, args.limit)
