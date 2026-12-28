"""Replay pairs from raw photographs with only the first pose known to the tracker.

Write aligned boards for eval_shaft.py. Rows without a reliable pose remain in the
denominator as misses. The second manual pose is used solely for alignment metrics.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import time

import cv2
import numpy as np

from contact_motion import BoardReference, SwingReference, project
from sections import nominal_corners, to_view_matrix
from shaft_data import SIDE, PPM


def move(image, degrees, fraction, scale):
    h, w = image.shape
    m = cv2.getRotationMatrix2D((w/2, h/2), degrees, scale)
    m[0, 2] += fraction*w
    return cv2.warpAffine(image, m, (w, h)), np.vstack((m, [0, 0, 1]))


def read(root, name):
    stem = Path(name).name.removesuffix("_flat0.jpg")
    data = json.loads((root / (stem + ".labels.json")).read_text())
    if not data.get("reviewed") or data.get("skip"):
        raise ValueError(f"Unreviewed reference {stem}")
    return cv2.imread(str(root / (stem + ".jpg")), 0), data["corners"]


def flat(image, corners):
    return cv2.warpPerspective(image, to_view_matrix(corners, SIDE), (SIDE, SIDE), borderValue=114)


def assess(tracker, image, truth):
    start = time.perf_counter()
    fit = tracker.track(image)
    latency = (time.perf_counter() - start) * 1000
    stats = dict(track_ms=latency, path=getattr(tracker, "path", "flow" if fit is not None else "lost"))
    if fit is not None:
        projected = project(to_view_matrix(truth, SIDE), fit)
        stats["error"] = float(np.linalg.norm(projected - nominal_corners(SIDE), axis=1).max() / PPM)
    return fit, stats


def report(rows):
    errors = [r["error"] for r in rows if "error" in r]
    timing = [r["track_ms"] for r in rows]
    print(Counter(r["path"] for r in rows), "above 3 mm", sum(x > 3 for x in errors),
          "max corner error mm p50/p90", np.round(np.percentile(errors, [50, 90]), 2) if errors else None,
          "tracking ms p50/p90", np.round(np.percentile(timing, [50, 90]), 2), flush=True)


def replay(records, root, output, swing):
    output.mkdir(parents=True, exist_ok=False)
    images = np.lib.format.open_memmap(output / "val.npy", mode="w+", dtype=np.uint8,
                                       shape=(len(records), 2, SIDE, SIDE))
    rows, baseline = [], []
    for i, record in enumerate(records):
        a, known = read(root, record["before"])
        b, truth = read(root, record["after"])
        if swing:
            sign = 1 if i % 2 else -1
            b, matrix = move(b, sign * 10, sign * .12, .95)
            truth = project(matrix, truth)
        _, old = assess(BoardReference(a, known), b, truth)
        fit, result = assess(SwingReference(a, known), b, truth)
        baseline.append(old)
        rows.append(dict(record, **result))
        if fit is not None:
            images[i] = [flat(a, known), flat(b, fit)]
        else:
            images[i].fill(0)
    images.flush()
    (output / "val.json").write_text(json.dumps(rows))
    (output / "baseline.json").write_text(json.dumps(baseline))
    print(output, "previous flow", flush=True)
    report(baseline)
    print(output, "with recovery and checks", flush=True)
    report(rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--root", type=Path, default=Path("Screenshots/Holdout"))
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    records = json.loads(args.manifest.read_text())
    for swing in (False, True):
        replay(records, args.root, args.out / ("swing" if swing else "original"), swing)
