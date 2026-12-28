"""Make chronological, board-aligned contact pairs from the reviewed personal v1 ZIP."""
import argparse
from collections import Counter
import itertools
import json
import math
from pathlib import Path
import random
import re
import zipfile

import cv2
import numpy as np

from sections import FLAT_SCALE, BOARD_MM

SIZE = 256
SCALE = FLAT_SCALE / BOARD_MM
STAMP = re.compile(r"(\d{8})-(\d\d)(\d\d)(\d\d)-(\d{3})")
NO_CHANGE = "steady"
REMOVE = "removal"
ADD = "arrival"


def transition(before, after):
    """Only keep an unambiguous single addition or an unambiguous negative."""
    if abs(len(before) - len(after)) > 1 and after:
        return None
    if len(before) > len(after):
        return (REMOVE, None) if transition(after, before) or not after else None
    unmatched = set()
    for assignment in itertools.permutations(range(len(after)), len(before)):
        if all(math.dist(a, after[j]) <= 5 for a, j in zip(before, assignment)):
            unmatched.add(tuple(sorted(set(range(len(after))) - set(assignment))))
    if len(unmatched) != 1:
        return None
    remaining = unmatched.pop()
    if not remaining:
        return NO_CHANGE, None
    tip = after[remaining[0]]
    return (ADD, tip) if math.hypot(*tip) <= 202 else None


def frame_key(name):
    match = STAMP.match(Path(name).name)
    if not match:
        raise ValueError(f"Unrecognised capture timestamp {name}")
    day, h, m, s, ms = map(int, match.groups())
    return day, ((h * 60 + m) * 60 + s) * 1000 + ms


def label_points(archive, name):
    labels = archive.read(name.replace("images/", "labels/").replace(".jpg", ".txt")).splitlines()
    return [tuple((float(v) - .5) / SCALE for v in line.split()[1:3])
            for line in labels if line.startswith(b"0 ")]


def pairs(archive, split):
    prefix = f"images/{split}/"
    files = sorted((n for n in archive.namelist() if n.startswith(prefix) and n.endswith("_flat0.jpg")),
                   key=frame_key)
    previous = None
    for name in files:
        day, time = frame_key(name)
        points = label_points(archive, name)
        if previous is not None:
            date, start, ref, old = previous
            if date == day and 300 <= time - start <= 10000 and max(len(old), len(points)) <= 3:
                item = transition(old, points)
                if item:
                    yield ref, name, *item
        previous = day, time, name, points


def prepare(archive, out, split, limit):
    rows = list(pairs(archive, split))
    print(split, "eligible", Counter(x[2] for x in rows), flush=True)
    if limit and len(rows) > limit:
        rows = sorted(random.Random(17).sample(rows, limit))
    if not rows:
        raise ValueError(f"No usable pairs for {split}")
    images = np.lib.format.open_memmap(out / f"{split}.npy", mode="w+", dtype=np.uint8,
                                       shape=(len(rows), 2, SIZE, SIZE))

    def read(name):
        encoded = np.frombuffer(archive.read(name), np.uint8)
        return cv2.resize(cv2.imdecode(encoded, cv2.IMREAD_GRAYSCALE), (SIZE, SIZE),
                          interpolation=cv2.INTER_AREA)

    previous = None
    for i, (ref, name, _, _) in enumerate(rows):
        images[i, 0] = images[i - 1, 1] if ref == previous else read(ref)
        images[i, 1] = read(name)
        previous = name
    images.flush()
    (out / f"{split}.json").write_text(json.dumps(rows))
    print(split, "prepared", Counter(x[2] for x in rows), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, default=Path("training/my_photos_all.zip"))
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--limit", type=int, default=0, help="Random training subset only")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    cv2.setNumThreads(1)
    with zipfile.ZipFile(args.archive) as source:
        for split in ("val", "train"):
            prepare(source, args.out, split, args.limit if split == "train" else 0)
