"""Evaluate the production visual check on manually reviewed phone snapshots.

Supply a JSON list of games. Each has a folder, a photos count and JPEG filenames
under baseline, occupied, obscured and optionally exclude. Every other
'empty' in a reviewed game must have been visually checked as a clear board.
Only images tagged 'dart-*' supply occupied references, never labels.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import subprocess

import cv2
import numpy as np
from from_captures import load_meta, flat_corners


def flat(path, meta):
    image = cv2.imread(str(path), cv2.IMREAD_GRAYSCALE)
    hom = cv2.getPerspectiveTransform(np.float32(meta["corners"]), flat_corners())
    return cv2.warpPerspective(image, hom, (640, 640), borderValue=114)


def clip_pairs(index):
    """The two most recent archived looks, ending on the exact callback frame.

    Half-resolution luma is only a proxy for the original RGB board crop.
    Keep session boundaries, overlapping clips and missing board fits explicit.
    """
    from sequence_v4 import read_clip
    pairs, looks = {}, {}
    for line in index.read_text(encoding="utf-8").splitlines():
        clip, images = read_clip(Path(json.loads(line)["path"]))
        session = clip["session"]
        for frame, image in zip(clip["frames"], images):
            if "hint" in frame:
                looks.setdefault(session, {})[frame["id"]] = (frame, image)
    for session, frames in looks.items():
        previous = None
        for key in sorted(frames):
            frame, image = frames[key]
            if previous and frame["hint"].get("removed") and 0 < frame["time"] - previous[0]["time"] <= 2500:
                pairs[session, key] = [previous, (frame, image)]
            previous = (frame, image)
    return pairs


def check(worker, frame):
    worker.stdin.write(b"\x02" + frame)
    worker.stdin.flush()
    remaining, removed, accepted, elapsed = worker.stdout.readline().decode().split()
    return dict(remaining=None if remaining == "null" else int(remaining),
                removed=int(removed), accepted=accepted == "true", desktop_ms=int(elapsed)/1e6)


def evaluate_pair(worker, pair, references):
    results = []
    for frame, image in pair:
        hint = frame["hint"]
        blockers = [key for key in ("hand", "moved", "pending", "scores") if hint.get(key)]
        result = dict(frame=frame["id"], time=frame["time"], blockers=blockers)
        if references and hint.get("board"):
            # CameraFrame.halfGray averages 2x2 source pixels.
            corners = (np.float32(hint["board"]) - 0.5) / 2
            hom = cv2.getPerspectiveTransform(corners, flat_corners())
            flat_image = cv2.warpPerspective(image, hom, (640, 640), borderValue=114)
            result.update(check(worker, flat_image.tobytes()))
        results.append(result)
    return results


def run(worker, game, pairs):
    paths = sorted(Path(game["folder"]).rglob("*.jpg"))
    names = {path.name for path in paths}
    if not paths or len(names) != len(paths):
        raise ValueError("Missing or ambiguous source photos")
    used = set()
    for group in ("baseline", "occupied", "obscured", "exclude"):
        members = set(game.get(group, ()))
        if not members <= names or members & used:
            raise ValueError("Missing or conflicting photo in " + group)
        used.update(members)
    if len(paths) != game["photos"]:
        raise ValueError("Review updated source files first")
    records = []
    baseline = full = None
    photos = {path: load_meta(path) for path in paths if path.name not in game.get("exclude", [])}
    if any(not meta or "note" not in meta for meta in photos.values()):
        raise ValueError("Every included JPEG needs the original capture metadata")
    # The phone may write both a score and a pull for the same camera frame.
    pull_times = {p.name[:19] for p, meta in photos.items() if meta["note"] == "empty"}
    session = None
    for path, meta in photos.items():
        name = path.name
        if session != meta.get("sequenceSession"):
            session = meta.get("sequenceSession")
            baseline = full = None
        note = meta["note"]
        if name in game["baseline"]:
            baseline, full = name, None
            worker.stdin.write(b"\x00" + flat(path, meta).tobytes())
        elif note.startswith("dart-") and baseline and name[:19] not in pull_times:
            full = name
            worker.stdin.write(b"\x01" + flat(path, meta).tobytes())
        elif note == "empty":
            label = ("occupied" if name in game["occupied"] else
                     "obscured" if name in game["obscured"] else "clear")
            frame = flat(path, meta).tobytes()
            row = dict(game=game["folder"], photo=name, label=label, baseline=baseline, full=full)
            pair = pairs.get((session, meta.get("sequenceFrame")))
            if pair:
                row["pair"] = evaluate_pair(worker, pair, baseline and full)
            if baseline and full:
                row.update(check(worker, frame))
            records.append(row)
            # Keep the older reference after successful checks. Use reviewed clear
            # images to restart after exclusions or failures, never the false clears.
            if label == "clear":
                worker.stdin.write(b"\x03" if row.get("accepted") else b"\x00" + frame)
                baseline, full = name, None
    return records


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("review", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--sequences", type=Path, help="Optional sequence_v4.py sequences.jsonl")
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    pairs = clip_pairs(args.sequences) if args.sequences else {}
    records = []
    with subprocess.Popen([args.java, "-cp", args.classpath, str(Path(__file__).with_name("PullReplay.java"))],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as worker:
        for game in json.loads(args.review.read_text()):
            records.extend(run(worker, game, pairs))
        worker.stdin.close()
        if worker.wait():
            raise SystemExit("Replay failed")
    args.out.write_text(json.dumps(records, indent=2))
    print(Counter((r["label"], r.get("accepted")) for r in records))
    linked = [r for r in records if "pair" in r]
    if linked:
        def outcome(pair):
            if any("accepted" not in f for f in pair):
                return "missing"
            return "both" if all(f["accepted"] for f in pair) else "blocked"
        print("Archive pairs", Counter((r["label"], outcome(r["pair"])) for r in linked))
    times = [r["desktop_ms"] for r in records if "desktop_ms" in r]
    if times:
        print("Desktop check ms p50 p90", np.percentile(times, [50, 90]))
