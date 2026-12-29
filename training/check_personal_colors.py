"""Compare Personal predictions with reviewed contacts on rectified photos or matched phone frames."""
import argparse
from collections import defaultdict
from contextlib import nullcontext
from pathlib import Path
import json

import cv2
import numpy as np
from audit_v4 import side
from eval_real import Tally, MM_TO_FLAT, to_mm_matrix, apply, score_of
from from_captures import flat_corners, load_meta
from replay_auto3 import load_net, predict, tips, read_probe


def selection(index, source, limit):
    grouped = defaultdict(list)
    with index.open(encoding="utf-8") as file:
        for row in map(json.loads, file):
            include = row["split"] == "reserve" if source == "reserve" else row["source"] == source
            if include and row["state"] == "reviewed":
                grouped[row["source"]].append(row)
    for name in sorted(grouped):
        # A deterministic sample chosen without looking at detector results.
        yield from sorted(grouped[name], key=lambda r: r["pixels"])[:limit]


def run(index, candidate, source, per_source=None, out=None):
    net = load_net(candidate)
    metrics = {name: Tally() for name in ("RGB", "BGR")}
    reflected = 0
    with out.open("w", encoding="utf-8") if out else nullcontext() as results:
        for row in selection(index, source, per_source):
            rgb = cv2.cvtColor(cv2.imread(row["path"]), cv2.COLOR_BGR2RGB)
            corners = row["corners"]
            truth = apply(to_mm_matrix(corners), row["darts"])
            hom = cv2.getPerspectiveTransform(np.float32(corners), flat_corners())
            image = cv2.warpPerspective(rgb, hom, (640, 640), borderValue=(114, 114, 114))
            mirrored = side(corners).startswith("left_")
            if mirrored:
                image = image[:, ::-1]
                reflected += 1
            info = dict(path=row["path"], mirrored=mirrored, truth=truth.tolist())
            for name, view in (("RGB", image), ("BGR", image[:, :, ::-1])):
                detections = tips(predict(net, view))
                mm = [(((640-x if mirrored else x)-320)/MM_TO_FLAT, (y-320)/MM_TO_FLAT)
                      for x, y, score in detections if score >= .35]
                metrics[name].add(truth, mm)
                info[name] = mm
            if results is not None:
                print(json.dumps(info), file=results, flush=True)
    if not metrics["RGB"].photos:
        raise ValueError("No matching reviewed photos")
    print(source, "reflected", reflected)
    report(metrics)


def measure_pairs(index, folder, candidate, out, viewer=None):
    """Match the exact camera analysis by folder and timing, never a nearby throw."""
    photos = defaultdict(list)
    for row in selection(index, "reserve", None):
        path = Path(row["path"])
        if not path.is_relative_to(folder):
            continue
        meta = load_meta(path) or {}
        if meta.get("timing"):
            photos[path.parent, meta["timing"]].append(row)
    net = load_net(candidate)
    metrics = {name: Tally() for name in ("phone", "RGB")}
    seen, comparisons = set(), []
    with out.open("w", encoding="utf-8") as results:
        for path in sorted(folder.rglob("auto[34567]-*.png")):
            rgb, meta, raw, _ = read_probe(path)
            key = path.parent, meta.get("timing")
            matches = photos.get(key, [])
            if len(matches) != 1 or raw is None or not meta.get("fresh"):
                continue
            if key in seen:
                raise ValueError(f"Ambiguous camera identity {path}")
            seen.add(key)
            row = matches[0]
            hom = to_mm_matrix(row["corners"])
            truth = apply(hom, row["darts"])
            # This exact warp already includes reflection, when used on the phone.
            back = hom @ np.asarray(meta["flatToFrame"], dtype=np.float64).reshape(3, 3)
            info = dict(path=row["path"], probe=path.as_posix(), mirrored=meta["mirrored"],
                        truth=truth.tolist())
            actual = tips(raw.reshape(8400, 9))
            recorded = [(x*640, y*640, score) for cls, score, x, y in meta["marks"] if cls == 0]
            if len(actual) != len(recorded) or not np.allclose(sorted(actual), sorted(recorded), atol=.0002, rtol=0):
                raise ValueError(f"Saved output disagrees with phone detections in {path}")
            revised = tips(predict(net, rgb))
            for name, predictions in (("phone", actual), ("RGB", revised)):
                marks = [(x, y) for x, y, score in predictions if score >= .35]
                mm = apply(back, marks)
                metrics[name].add(truth, mm)
                info[name] = mm.tolist()
            print(json.dumps(info), file=results, flush=True)
            if viewer:
                flat = apply(np.linalg.inv(back), truth)
                manual = [[float(x), float(y), score_of(*contact)]
                          for (x, y), contact in zip(flat, truth)]
                comparisons.append(dict(path=path.as_posix(), time=meta["time"], mirrored=meta["mirrored"],
                                        phoneTips=actual, cpuTips=revised, manual=manual, rawTipsMatch=True))
    if not seen:
        raise ValueError("No matching original probe and reviewed photo pairs")
    report(metrics)
    if viewer:
        from compare_probes import build
        print(build(comparisons, viewer))


def report(metrics):
    for name, tally in metrics.items():
        print(name, "scored", tally.right, "of", tally.truth, "matched", tally.matched,
              "extra", tally.found - tally.matched, "all correct", tally.perfect, "of", tally.photos)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("index", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--source", default="Holdout2")
    parser.add_argument("--per-source", type=int, help="Limit each source by sorted image digest")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--probes", type=Path, help="Compare actual raw phone results from this folder")
    parser.add_argument("--viewer", type=Path, help="Local HTML overlay for --probes")
    args = parser.parse_args()
    if args.viewer and not args.probes:
        parser.error("--viewer requires --probes")
    cv2.setNumThreads(1)
    if args.probes:
        if not args.out or args.per_source:
            parser.error("--probes requires --out and all matching pairs")
        measure_pairs(args.index, args.probes, args.candidate, args.out, args.viewer)
    else:
        run(args.index, args.candidate, args.source, args.per_source, args.out)
