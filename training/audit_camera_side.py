"""Audit Auto's camera side selection in original phone JPEGs, without treating detections as truth.

python training/audit_camera_side.py Screenshots/SESSION/Training
python training/audit_camera_side.py Screenshots/SESSION/Training --model app/src/debug/assets/dartnet_personal.tflite --out models/side.jsonl

The optional paired run compares strong marks on both orientations of the same
flattened JPEG. It uses recorded corners, a desktop runtime and no temporal tracker.
Manual fixes can be made on later images. Neither a fix marker nor a network's
score is a reviewed contact label. Do not report the mark counts as accuracy.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

import cv2
import numpy as np

import eval_real as ev
from from_captures import load_meta


def horizontal_ratio(corners):
    fit = np.linalg.inv(ev.to_mm_matrix(corners))
    # Project both endpoints of the horizontal diameter relative to the bull.
    h = 170 * fit[2, 0] / fit[2, 2]
    if not np.isfinite(h) or abs(h) >= 1:
        raise ValueError("Invalid horizontal diameter")
    return float((1 + h) / (1 - h))


def candidates(net, image, mirror):
    if mirror:
        image = cv2.flip(image, 1)
    marks = []
    for cls, score, u, v in net.run(image, min_score=ev.DART_SCORE):
        if cls != 0:
            continue
        x = (ev.SIZE - 1 - u if mirror else u) - ev.SIZE / 2
        y = v - ev.SIZE / 2
        x, y = x / ev.MM_TO_FLAT, y / ev.MM_TO_FLAT
        marks.append(dict(x=x, y=y, confidence=score, score=ev.score_of(x, y)))
    return marks


def audit(folder, model=None):
    if model:
        # Same suppression distance as YoloDecoder, with strong tips only.
        ev.WEAK = True
        net = ev.Net(str(model))
    for photo in sorted(folder.rglob("*.jpg")):
        meta = load_meta(photo)
        if not meta:
            continue
        timing = meta.get("timing", "")
        mode = re.search(r"auto=(true|false) reflected=(true|false)", timing)
        ratio = horizontal_ratio(meta["corners"])
        row = dict(file=photo.relative_to(folder).as_posix(), ratio=ratio,
                   auto=mode[1] == "true" if mode else None,
                   reflected=mode[2] == "true" if mode else None,
                   correction=meta.get("fix", {}).get("now"))
        if model:
            rgb = cv2.cvtColor(cv2.imread(str(photo)), cv2.COLOR_BGR2RGB)
            h = cv2.getPerspectiveTransform(np.float32(meta["corners"]), ev.flat_corners())
            image = cv2.warpPerspective(rgb, h, (ev.SIZE, ev.SIZE), borderValue=(114, 114, 114))
            row["direct"] = candidates(net, image, False)
            row["mirrored"] = candidates(net, image, True)
        yield row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--model", type=Path)
    parser.add_argument("--out", type=Path, help="Local per-photo findings. Supply a new file path.")
    args = parser.parse_args()
    cv2.setNumThreads(1)
    rows = list(audit(args.folder, args.model))
    if not rows:
        parser.error("No camera JPEGs with embedded corner measurements")
    if args.out:
        with args.out.open("x", encoding="utf-8") as out:
            for row in rows:
                print(json.dumps(row), file=out)
    print("Photos", len(rows), "Auto metadata (enabled, reflected)", Counter(
        (r["auto"], r["reflected"]) for r in rows))
    for low, high in [(0, 1), (1, 1.04), (1.04, 1.2), (1.2, float("inf"))]:
        group = [r for r in rows if low < r["ratio"] <= high]
        if not group:
            continue
        auto = [r for r in group if r["auto"]]
        print(f"{low} < ratio <= {high}, photos {len(group)}, observed Auto reflections "
              f"{sum(r['reflected'] for r in auto)}/{len(auto)}")
        if args.model:
            for name in ("direct", "mirrored"):
                marks = [p for r in group for p in r[name]]
                print(name, "strong marks", len(marks), "at least 0.75", sum(
                    p["confidence"] >= .75 for p in marks))


if __name__ == "__main__":
    main()
