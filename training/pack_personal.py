"""Build a single Kaggle ZIP from reviewed captures. Run from the repository root.

    python training/pack_personal.py

Read both holdouts first so identical training frames cannot leak into evaluation.
Keep one whole and one flat view per capture, with close-pair jitter in train only.
"""
import argparse
import hashlib
import json
import zipfile
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import cv2
import numpy as np

from from_captures import closest_pair_mm, flattened, jpeg_comment, whole_frame


FOLDERS = {"Holdout2": "test", "Holdout": "val", "TrainingV3": "train",
           "Training-a": "train", "Training-b": "train"}


def prepare(photo, split=None):
    sidecar = photo.with_suffix(".labels.json")
    if not sidecar.exists():
        return "missing_label"
    meta = json.loads(sidecar.read_bytes())
    if meta.get("skip"):
        return "skip"
    if not meta.get("reviewed"):
        return "unreviewed"
    data = photo.read_bytes()
    if "unsettled" in (jpeg_comment(data) or "").lower():
        return "unsettled"
    corners, darts = meta["corners"], meta["darts"]
    if len(corners) != 4 or not np.isfinite(np.array(corners + darts, dtype=float)).all():
        return "invalid_points"
    if not cv2.isContourConvex(np.array(corners, np.float32)[[0, 3, 1, 2]]):
        return "invalid_board"
    img = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
    if img is None:
        raise ValueError(f"Cannot decode {photo}")
    digest = hashlib.sha256(img).digest()
    rng = np.random.RandomState(int.from_bytes(digest[:4], "big"))
    views = [("whole", whole_frame(img, corners, darts)),
             ("flat0", flattened(img, corners, darts, rng, 0))]
    gap = closest_pair_mm(corners, darts)
    if (split or FOLDERS[photo.parent.name]) == "train" and gap is not None and gap < 10:
        views.extend((f"close{k}", flattened(img, corners, darts, rng, 0.012)) for k in range(4))
    samples = {}
    for kind, (picture, lines) in views:
        if lines is None:
            if kind != "whole":
                raise ValueError(f"Clipped {kind} board in {photo}")
            continue
        ok, jpg = cv2.imencode(".jpg", picture, [cv2.IMWRITE_JPEG_QUALITY, 95])
        if not ok:
            raise ValueError(f"Cannot encode {photo}")
        samples[kind] = jpg.tobytes(), "\n".join(lines) + "\n"
    return (img.shape, digest), samples


def build(root, archive):
    seen, stems, stats = {}, set(), {}
    cv2.setNumThreads(1)
    with ThreadPoolExecutor(8) as pool:
        for folder, split in FOLDERS.items():
            photos = sorted((root / folder).glob("*.jpg"))
            if not photos:
                raise ValueError(f"No JPEGs in {root / folder}")
            counts = stats[folder] = Counter(input=len(photos))
            for start in range(0, len(photos), 128):
                batch = photos[start:start + 128]
                for photo, result in zip(batch, pool.map(prepare, batch)):
                    if isinstance(result, str):
                        counts[result] += 1
                        continue
                    key, views = result
                    if key in seen:
                        counts[f"duplicate_of_{seen[key]}"] += 1
                        continue
                    if photo.stem in stems:
                        raise ValueError(f"Conflicting capture name {photo.stem}")
                    seen[key] = split
                    stems.add(photo.stem)
                    counts["sources"] += 1
                    for kind, (image, label) in views.items():
                        stem = f"{photo.stem}_{kind}"
                        archive.writestr(f"images/{split}/{stem}.jpg", image)
                        archive.writestr(f"labels/{split}/{stem}.txt", label)
                        counts[kind] += 1
                        counts["pairs"] += 1
                if start % 2048 == 0:
                    print(folder, start + len(batch), counts, flush=True)
            if not counts["sources"]:
                raise ValueError(f"No usable captures in {folder}")
            print(folder, counts, flush=True)
    manifest = {"schema": "open-darts-personal-v1", "splits": FOLDERS, "counts": stats}
    archive.writestr("personal_darts.json", json.dumps(manifest, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("Screenshots"))
    parser.add_argument("--out", type=Path, default=Path("training/my_photos_all.zip"))
    args = parser.parse_args()
    if args.out.exists():
        raise FileExistsError(args.out)
    partial = args.out.with_suffix(".zip.partial")
    with zipfile.ZipFile(partial, "x", allowZip64=True) as archive:
        build(args.root, archive)
    partial.rename(args.out)
    print(args.out, args.out.stat().st_size, "bytes")
