"""Pack the audited, private captures collected after Personal v1 and its starting weights.

Run prepare_v4.py then audit_v4.py against the same directory first. The reserve
becomes training data in this experiment. Keep the two v1 holdouts unchanged.
"""
import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import zipfile

import cv2

from audit_v4 import review_reasons
from pack_personal import prepare

WEIGHTS = "personal_v1_epoch25.pth"
SHA256 = "8d5a2874a6b59bd6e2d91927212d177060e40652dcb5abfecae01723cbd163ca"


def checked_rows(index):
    def read(name):
        return list(map(json.loads, (index / name).read_bytes().splitlines()))

    photos = read("photos.jsonl")
    checked = read("reserve_checked.jsonl")
    reserve = [r for r in photos if r["split"] == "reserve"]
    if not checked or checked != [r for r in reserve if r["state"] == "reviewed" and not review_reasons(r)]:
        raise ValueError("Incomplete or stale audit. Rebuild the index and audit together.")
    old = {r["pixels"] for r in photos if r["split"] != "reserve" and "pixels" in r}
    keys = {r["pixels"] for r in checked}
    if old & keys or len(keys) != len(checked):
        raise ValueError("Repeated pixels in update or overlap with v1")
    counts = Counter(r["state"] for r in reserve if r["state"] != "reviewed")
    counts["flagged"] = len(reserve) - sum(counts.values()) - len(checked)
    return checked, counts


def encode(row):
    photo = Path(row["path"])
    labels = json.loads(photo.with_suffix(".labels.json").read_bytes())
    if any(row[key] != labels[key] for key in ("corners", "darts")):
        raise ValueError(f"Labels changed after audit for {photo}")
    if any(not (0 <= x < row["width"] and 0 <= y < row["height"]) for x, y in row["corners"]):
        return {}
    result = prepare(photo, split="train")
    if isinstance(result, str) or result[0][1].hex() != row["pixels"]:
        raise ValueError(f"Capture changed after audit for {photo}")
    # Do not silently turn a tip near the edge into an unlabelled example.
    return {name: pair for name, pair in result[1].items()
            if len(pair[1].splitlines()) == 4 + len(row["darts"])}


def defer_for_review(checked, queue):
    # A model disagreement is a reason to look at the source, never a new label.
    deferred = {r["path"]: r["pixels"] for r in queue}
    if len(deferred) != len(queue) or not deferred.items() <= {r["path"]: r["pixels"] for r in checked}.items():
        raise ValueError("Duplicate or unknown capture in review queue")
    return [r for r in checked if r["path"] not in deferred]


def pack(index, checkpoint, out, defer=None):
    if out.exists():
        raise FileExistsError(out)
    weights = checkpoint.read_bytes()
    if hashlib.sha256(weights).hexdigest() != SHA256:
        raise ValueError("Expected best_ckpt.pth from the 25-epoch Personal v1 run")
    checked, excluded = checked_rows(index)
    if defer:
        queue = json.loads(defer.read_bytes())
        checked = defer_for_review(checked, queue)
        excluded["deferred"] = len(queue)
    partial = out.with_suffix(".zip.partial")
    counts = defaultdict(Counter)
    cv2.setNumThreads(1)
    with zipfile.ZipFile(partial, "x", allowZip64=True) as z, ThreadPoolExecutor(6) as pool:
        for i in range(0, len(checked), 64):
            batch = checked[i:i + 64]
            for row, views in zip(batch, pool.map(encode, batch)):
                if not views:
                    excluded["clipped"] += 1
                    continue
                count = counts[row["source"]]
                count["sources"] += 1
                count["contacts"] += len(row["darts"])
                count["close"] += int(row["close"])
                count["pairs"] += len(views)
                for kind, (image, label) in views.items():
                    stem = f"after_{row['pixels']}_{kind}"
                    z.writestr(f"images/train/{stem}.jpg", image)
                    z.writestr(f"labels/train/{stem}.txt", label)
                    count[kind] += 1
            if i % 512 == 0:
                print(i + len(batch), "of", len(checked), flush=True)
        if not counts:
            raise ValueError("Empty training update")
        manifest = dict(schema="open-darts-after-ab-v1", counts=counts, excluded=excluded,
                        weights=WEIGHTS, sha256=SHA256)
        z.writestr(WEIGHTS, weights)
        z.writestr("personal_update.json", json.dumps(manifest, indent=2))
    partial.rename(out)
    print(out, out.stat().st_size, "bytes", sum(counts.values(), Counter()), excluded)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--index", type=Path, required=True)
    parser.add_argument("--checkpoint", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--defer", type=Path, help="Local queue of photos awaiting a contact recheck")
    args = parser.parse_args()
    pack(args.index, args.checkpoint, args.out, args.defer)
