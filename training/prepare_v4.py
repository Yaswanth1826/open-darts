"""Index original V4 captures without trusting model proposals or editing source files."""
import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import re

import cv2
import numpy as np

from from_captures import closest_pair_mm, jpeg_comment

# Both historical holdouts have been inspected. Keep them out of training.
SPLITS = {"Holdout2": "legacy_test", "Holdout": "legacy_val",
          "TrainingV3": "train", "Training-a": "train", "Training-b": "train"}
NEW = re.compile(r"Training(?:281226-\d+|-auto-?\d+|-sequences.*)", re.I)


def photo_record(path):
    data = path.read_bytes()
    image = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
    row = {"path": path.as_posix()}
    if image is None:
        return dict(row, state="broken")
    height, width = image.shape[:2]
    row.update(width=width, height=height, pixels=hashlib.sha256(image).hexdigest())
    try:
        meta = json.loads(jpeg_comment(data) or "{}")
    except ValueError:
        meta = {}
    note = row["note"] = meta.get("note", "")
    match = re.search(r"reflected=(true|false)", meta.get("timing", ""))
    row["mirror_hint"] = match[1] == "true" if match else None
    if "sequenceSession" in meta:
        row["session"] = meta["sequenceSession"]
        row["frame"] = meta.get("sequenceFrame")
    if "unsettled" in note:
        return dict(row, state="unsettled")
    side = path.with_suffix(".labels.json")
    if not side.is_file():
        return dict(row, state="review")
    try:
        labels = json.loads(side.read_bytes())
        if labels.get("skip"):
            return dict(row, state="skip")
        if labels.get("reviewed") is not True:
            return dict(row, state="review")
        corners, darts = labels["corners"], labels["darts"]
        pts = np.array(corners + darts, np.float32)
        if (len(corners) != 4 or pts.shape != (4 + len(darts), 2) or not np.isfinite(pts).all()
                or not cv2.isContourConvex(pts[[0, 3, 1, 2]])
                or np.any(pts[4:] < 0) or np.any(pts[4:] >= (width, height))):
            return dict(row, state="invalid")
        gap = closest_pair_mm(corners, darts)
        return dict(row, state="reviewed", corners=corners, darts=darts, close=gap is not None and gap < 10)
    except (ValueError, KeyError, TypeError, AttributeError, cv2.error):
        return dict(row, state="invalid")


def classify(rows):
    groups = defaultdict(list)
    for row in rows:
        if "pixels" in row:
            groups[row["width"], row["height"], row["pixels"]].append(row)
    for group in groups.values():
        # A new, unassigned session must never leak training pixels into a future test.
        old = [r for r in group if r["source"] in SPLITS]
        if old:
            for row in group:
                if row not in old:
                    row["state"] = "legacy_overlap"
            group = old
        # Reserve even excluded holdout frames. Prefer reviewed copies, then fixes.
        def priority(r):
            return ({"legacy_test": 0, "legacy_val": 1}.get(r["split"], 2),
                    r["state"] != "reviewed", r["state"] != "review", not r["note"].startswith("fix-"))
        keep = min(group, key=priority)
        for row in group:
            if row is not keep:
                row.update(state="duplicate", duplicate_of=keep["path"])


def queue_item(row):
    fix = row["note"].startswith("fix-")
    return dict(path=row["path"], score=1 + 4 * fix + 2 * bool(row["mirror_hint"]),
                reasons=[row["source"], row["note"] or "check board and contacts"],
                manual_contacts=True)


def public_inventory(base):
    deep = base / "deepdarts"
    scribe = base / "dartscribe" / "yolo_darts"
    return {"DeepDarts": {"images": sum(1 for p in (deep / "cropped_images").rglob("*")
                                       if p.suffix.lower() in (".jpg", ".jpeg", ".png")),
                          "labels_present": (deep / "labels.pkl").is_file()},
            "DartScribe": {split: sum(1 for p in (scribe / "images" / split).glob("*")
                                      if (scribe / "labels" / split / (p.stem + ".txt")).is_file())
                           for split in ("train", "val", "test")}}


def save(path, data):
    path.write_text(json.dumps(data, indent=2, allow_nan=False) + "\n", encoding="utf-8")


def lines(path, rows):
    with path.open("w", encoding="utf-8") as f:
        for row in rows:
            print(json.dumps(row, allow_nan=False), file=f)


def sources(root):
    # A phone batch can contain several modes, including a mixed-mode log.
    # Preserve its subfolders as separate sources without counting the parent again.
    folders = [root / name for name in SPLITS]
    for folder in sorted(p for p in root.iterdir() if p.is_dir()):
        if NEW.fullmatch(folder.name):
            folders.append(folder)
        elif re.fullmatch(r"Training-auto-?\d+-plus", folder.name, re.I):
            folders.extend(sorted(p for p in folder.iterdir() if p.is_dir() and p.name.lower().startswith("training-")))
    return folders


def build(root, out, models):
    folders = sources(root)
    cv2.setNumThreads(1)
    rows, counts = [], {}
    with ThreadPoolExecutor(6) as pool:
        for folder in folders:
            paths = sorted(p for p in folder.rglob("*") if p.suffix.lower() in (".jpg", ".jpeg"))
            if not paths and folder.name in SPLITS:
                raise ValueError(f"Missing original photos in {folder}")
            print(folder, len(paths), flush=True)
            for start in range(0, len(paths), 128):
                for row in pool.map(photo_record, paths[start:start + 128]):
                    rows.append(dict(row, source=folder.relative_to(root).as_posix(), split=SPLITS.get(folder.name, "reserve")))
    classify(rows)
    for folder in folders:
        name = folder.relative_to(root).as_posix()
        counts[name] = Counter(r["state"] for r in rows if r["source"] == name)
    train = [r for r in rows if r["state"] == "reviewed" and r["split"] == "train"]
    queue = sorted((queue_item(r) for r in rows if r["state"] == "review"), key=lambda q: -q["score"])
    summary = dict(schema="open-darts-v4-index-1", sources=counts, photos=len(rows),
                   train=len(train), close_train=sum(r["close"] for r in train),
                   review=len(queue), public_inventory_only=public_inventory(models))
    out.mkdir(parents=True, exist_ok=True)
    lines(out / "photos.jsonl", rows)
    lines(out / "train.jsonl", train)
    save(out / "review.json", queue)
    save(out / "summary.json", summary)
    print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("Screenshots"))
    parser.add_argument("--out", type=Path, default=Path("models/dataset_v4"))
    parser.add_argument("--models", type=Path, default=Path("models"))
    args = parser.parse_args()
    build(args.root, args.out, args.models)
