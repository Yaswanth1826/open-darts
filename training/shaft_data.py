"""Build local before/after training crops and full validation boards from reviewed flat views."""
import argparse
import json
from pathlib import Path
import random
import zipfile

import cv2
import numpy as np

from contact_pairs import ADD, REMOVE, label_points, pairs, SCALE

SIDE = 640
PPM = SIDE * SCALE
CROP = 160


def pixel(xy):
    return np.asarray(xy) * PPM + SIDE / 2


def read(archive, name):
    buf = np.frombuffer(archive.read(name), np.uint8)
    view = cv2.imdecode(buf, cv2.IMREAD_GRAYSCALE)
    if view is None or view.shape != (SIDE, SIDE):
        raise ValueError(f"Bad view {name}")
    return view


def negative_center(a, b, old, kind, rng):
    # Include removals, pre-existing tips, moving flights and camera registration errors.
    if old and (kind == REMOVE or rng.random() < .5):
        return pixel(rng.choice(old))
    delta = cv2.absdiff(a, b)
    energy = cv2.blur(delta, (25, 25))
    cv2.circle(energy, (320, 320), 500, 0, 400)
    return np.array(cv2.minMaxLoc(energy)[3])


def prepare(z, output, split, limit):
    rows = list(pairs(z, split))
    train = split == "train"
    rng = random.Random(31)
    if train and limit:
        rows = sorted(rng.sample(rows, min(len(rows), limit)))
    side = CROP if train else SIDE
    data = np.lib.format.open_memmap(output / f"{split}.npy", mode="w+", dtype=np.uint8,
                                    shape=(len(rows), 2, side, side))
    records = []
    last = b = None
    for i, (ref, name, kind, point) in enumerate(rows):
        a = b if ref == last else read(z, ref)
        b = read(z, name)
        last = name
        old = label_points(z, ref)
        if train:
            center = pixel(point) if point is not None else negative_center(a, b, old, kind, rng)
            origin = np.clip(np.round(center).astype(int) - side // 2, 0, SIDE - side)
            x, y = origin
            data[i] = [im[y:y+side, x:x+side] for im in (a, b)]
            target = (center - origin).tolist() if point is not None else None
        else:
            data[i] = [a, b]
            target = pixel(point).tolist() if point is not None else None
        records.append(dict(before=ref, after=name, kind=kind, target=target, old=old))
        if i % 2000 == 0:
            print(split, i, "/", len(rows), flush=True)
    data.flush()
    (output / f"{split}.json").write_text(json.dumps(records))
    print(split, len(rows), "arrivals", sum(r["kind"] == ADD for r in records), flush=True)
    return {n.split("/")[-1] for row in rows for n in row[:2]}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, default=Path("training/my_photos_all.zip"))
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--limit", type=int, default=0, help="Random training subset only")
    parser.add_argument("--include-test", action="store_true", help="Also prepare the independent camera-side replay")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    cv2.setNumThreads(1)
    with zipfile.ZipFile(args.archive) as source:
        validation = prepare(source, args.out, "val", 0)
        training = prepare(source, args.out, "train", args.limit)
        if training & validation:
            raise ValueError("Shared frames across splits")
        if args.include_test:
            test = prepare(source, args.out, "test", 0)
            if test & (training | validation):
                raise ValueError("Shared test frames")
