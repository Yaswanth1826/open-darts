"""Builds the before/after training pairs for the section model from the labelled photos.

A sample is an "after" photo and a "before" photo from the same session (a few seconds earlier). Both are flattened with
their own corners, so a camera that moved between them is registered by the flattening. The darts that are in the after
photo but not in the before photo (by board position, in mm) are the *new* darts. The model learns to find those only,
which is what keeps pulled darts, the hand and shadows from counting as throws.

    python build_pairs.py ..\\Screenshots\\Training ..\\Screenshots\\Holdout --out ..\\models\\pairs

Photos under a folder named Holdout become the "val" split; everything else is "train" (and never uses val photos as
reference). Writes train.jsonl and val.jsonl, one sample per line, and prints a summary.
"""
import argparse
import collections
import json
import os
import random
import re

import numpy as np

import sections

STAMP = re.compile(r"(\d{8})-(\d{6})-(\d{3})")
SAME_DART_MM = 12.0  # a dart found within this of a dart in the other photo is the same dart
MAX_GAP_S = 60.0
SESSION_GAP_S = 60.0
DEEPDARTS_TEST = {"d1": ["d1_03_03_2020", "d1_03_19_2020", "d1_03_23_2020", "d1_03_27_2020", "d1_03_28_2020", "d1_03_30_2020", "d1_03_31_2020"],
                  "d2": ["d2_03_03_2020", "d2_02_10_2021", "d2_02_03_2021_2"]}  # kept out, as prepare_deepdarts.py does


def stamp(name):
    m = STAMP.match(name)
    if not m:
        return None
    d, t, ms = m.groups()
    secs = int(t[:2]) * 3600 + int(t[2:4]) * 60 + int(t[4:])
    day = int(d[:4]) * 372 + int(d[4:6]) * 31 + int(d[6:])
    return day * 86400 + secs + int(ms) / 1000


def load_frames(folders):
    frames = []
    for folder in folders:
        for root, _, names in os.walk(folder):
            for name in names:
                if not name.endswith(".labels.json"):
                    continue
                photo = os.path.join(root, name[:-len(".labels.json")] + ".jpg")
                t = stamp(name)
                if t is None or not os.path.exists(photo):
                    continue
                with open(os.path.join(root, name)) as f:
                    label = json.load(f)
                if label.get("skip") or len(label.get("corners", [])) != 4:
                    continue
                frames.append({"photo": os.path.relpath(photo), "t": t, "corners": label["corners"],
                               "darts": label.get("darts", []), "reviewed": bool(label.get("reviewed")),
                               "split": "val" if "holdout" in root.lower() else "train"})
    frames.sort(key=lambda f: f["t"])
    return frames


def deepdarts_frames(folder, size=800, test_only=False):
    """Frames from the DeepDarts dataset (labels.pkl + cropped_images/<size>/...): throw by throw, board already square-on.
    The first four points of `xy` are the corners (same order as ours), the rest the darts, as shares of the picture."""
    import pandas as pd
    labels = pd.read_pickle(os.path.join(folder, "labels.pkl"))
    frames = []
    for k, (name, rows) in enumerate(sorted(labels.groupby("img_folder"))):
        if (name in DEEPDARTS_TEST.get(name[:2], [])) != test_only:  # test_only: just the sessions kept out of training
            continue
        number = lambda r: int(re.sub(r"\D", "", r) or 0)
        for i, row in enumerate(sorted(rows.itertuples(), key=lambda r: number(r.img_name))):
            photo = os.path.join(folder, "cropped_images", str(size), name, row.img_name)
            xy = np.array(row.xy, float) * size
            if len(xy) < 4 or not os.path.exists(photo):
                continue
            frames.append({"photo": os.path.relpath(photo), "t": k * 1e5 + i * 5.0, "corners": xy[:4].tolist(), "darts": xy[4:].tolist(),
                           "reviewed": True, "split": "val" if test_only else "train", "synthetic": True})
    frames.sort(key=lambda f: f["t"])
    return frames


def dartscribe_frames(folder, splits=("train",)):
    """Frames from the dartscribe photos in a yolo_darts folder (whole-frame pictures and their YOLO labels, 640 px): real
    side views taken throw by throw. The name is ds_<board>_<time>_<throw 0..3>_<device>_whole.jpg; throw 0 is the empty
    board and throw n shows darts 1..n. Class 1..4 are the corners, class 0 the dart tips."""
    pattern = re.compile(r"ds_(\w+?)_(\d{4}-\d\d-\d\dT[\d-]+)_(\d+)_(.+?)_whole\.jpg$")
    groups = {}
    for split in splits:
        images = os.path.join(folder, "yolo_darts", "images", split)
        if not os.path.isdir(images):
            continue
        for name in sorted(os.listdir(images)):
            m = pattern.match(name)
            label = os.path.join(folder, "yolo_darts", "labels", split, name[:-4] + ".txt")
            if not m or not os.path.exists(label):
                continue
            corners, darts = {}, []
            for line in open(label):
                cls, x, y = line.split()[:3]
                point = [float(x) * 640, float(y) * 640]
                if cls == "0":
                    darts.append(point)
                else:
                    corners[int(cls)] = point
            if len(corners) < 4:
                continue
            groups.setdefault(m.group(1, 2, 4), []).append((int(m.group(3)), os.path.join(images, name), [corners[c] for c in (1, 2, 3, 4)], darts))
    frames = []
    for k, (_, throws) in enumerate(sorted(groups.items())):
        for n, photo, corners, darts in sorted(throws, key=lambda t: t[0]):
            frames.append({"photo": os.path.relpath(photo), "t": k * 1e5 + n * 5.0, "corners": corners, "darts": darts,
                           "reviewed": True, "split": "train"})
    frames.sort(key=lambda f: f["t"])
    return frames


def sessions(frames):
    out, current = [], []
    for f in frames:
        if current and f["t"] - current[-1]["t"] > SESSION_GAP_S:
            out.append(current)
            current = []
        current.append(f)
    if current:
        out.append(current)
    return out


def board_darts(frame, size=384):
    return sections.to_mm(frame["darts"], frame["corners"], size)


def corner_move_px(a, b):
    return float(np.abs(np.array(a["corners"]) - np.array(b["corners"])).max())


def make_sample(after, before, kind):
    now = board_darts(after)
    old = board_darts(before) if before is not after else now
    new, kept = [], 0
    for i, p in enumerate(now):
        if len(old) and np.hypot(*(old - p).T).min() <= SAME_DART_MM:
            kept += 1
        else:
            new.append(i)
    removed = sum(1 for p in old if not len(now) or np.hypot(*(now - p).T).min() > SAME_DART_MM)
    return {
        "split": after["split"], "kind": kind, "synthetic": bool(after.get("synthetic")),
        "after": {k: after[k] for k in ("photo", "corners", "darts")},
        "before": {k: before[k] for k in ("photo", "corners", "darts")},
        "new": new, "new_scores": [sections.score_of(*now[i]) for i in new],
        "kept": kept, "removed": removed,
        "gap_s": round(after["t"] - before["t"], 2), "moved_px": round(corner_move_px(after, before), 1),
    }


def build(frames, seed=0, self_rate=0.1):
    rng = random.Random(seed)
    samples = []
    for run in sessions(frames):
        for i, after in enumerate(run):
            usable = lambda b: after["split"] == "val" or b["split"] == "train"
            back = [run[j] for j in range(max(0, i - 4), i) if after["t"] - run[j]["t"] <= MAX_GAP_S and usable(run[j])]
            if back:
                samples.append(make_sample(after, back[-1], "previous"))
                older = back[:-1]
                if older:
                    samples.append(make_sample(after, rng.choice(older), "older"))
            if after["darts"] and rng.random() < self_rate:
                samples.append(make_sample(after, after, "same"))
    return samples


def summary(samples):
    for split in ("train", "val"):
        rows = [s for s in samples if s["split"] == split]
        c = collections.Counter()
        for s in rows:
            c["new=%d" % min(len(s["new"]), 3)] += 1
            c["moved>6px"] += s["moved_px"] > 6
            c["pulled"] += s["removed"] > 0
        print(split, len(rows), dict(sorted(c.items())))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folders", nargs="+", help="folders with photos and .labels.json files (a folder named Holdout becomes the val split)")
    parser.add_argument("--out", default="../models/pairs")
    parser.add_argument("--seed", type=int, default=0)
    parser.add_argument("--deepdarts", help="folder with labels.pkl and cropped_images/800 (the DeepDarts dataset); adds its throw-by-throw pairs to train")
    parser.add_argument("--deepdarts-pairs", type=int, default=6000, help="keep this many DeepDarts pairs (random), so your own photos are not drowned")
    parser.add_argument("--dartscribe", help="folder holding yolo_darts/ (images and labels, from yolo_darts.tar) with the dartscribe photos; adds their real side-view throw pairs to train")
    parser.add_argument("--dartscribe-pairs", type=int, default=6000, help="keep this many dartscribe pairs (random)")
    args = parser.parse_args()
    frames = load_frames(args.folders)
    print(len(frames), "labelled frames,", sum(f["reviewed"] for f in frames), "reviewed")
    samples = build(frames, args.seed)
    if args.dartscribe:
        extra = build(dartscribe_frames(args.dartscribe), args.seed)
        random.Random(args.seed).shuffle(extra)
        print("dartscribe:", len(extra), "pairs, keeping", min(len(extra), args.dartscribe_pairs))
        samples += extra[:args.dartscribe_pairs]
    if args.deepdarts:
        extra = build(deepdarts_frames(args.deepdarts), args.seed)
        random.Random(args.seed).shuffle(extra)
        print("DeepDarts:", len(extra), "pairs, keeping", min(len(extra), args.deepdarts_pairs))
        samples += extra[:args.deepdarts_pairs]
    os.makedirs(args.out, exist_ok=True)
    for split in ("train", "val"):
        with open(os.path.join(args.out, split + ".jsonl"), "w") as f:
            for s in samples:
                if s["split"] == split:
                    f.write(json.dumps(s) + "\n")
    summary(samples)


if __name__ == "__main__":
    main()
