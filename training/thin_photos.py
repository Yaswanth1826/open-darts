"""Copy only the photos worth labelling out of a folder of raw app captures.

Photos are read in time order. One is kept when the darts the app saw changed since the last kept photo
(a dart added, removed or moved), when the app noted a correction ("fix"), when it is the first photo,
or when KEEP_EVERY photos have passed (so quiet stretches and empty boards still appear now and then).

    python thin_photos.py ../Screenshots/Training/Training031226/Training --out ../Screenshots/Training/Training031226_thin
"""
import argparse
import json
import math
import shutil
from pathlib import Path

from from_captures import read_comment


def meta(path):
    try:
        return json.loads(read_comment(path))
    except Exception:
        return None


def same_darts(a, b, tol):
    if len(a) != len(b):
        return False
    left = list(b)
    for p in a:
        hit = next((q for q in left if math.hypot(p[0] - q[0], p[1] - q[1]) <= tol), None)
        if hit is None:
            return False
        left.remove(hit)
    return True


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("folder")
    ap.add_argument("--out", required=True)
    ap.add_argument("--tol", type=float, default=8, help="pixels a dart may drift and still count as unchanged")
    ap.add_argument("--keep-every", type=int, default=12, help="always keep one photo in this many")
    args = ap.parse_args()

    photos = sorted(Path(args.folder).rglob("*.jpg"))
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    last = None
    since = 0
    kept = {"first": 0, "changed": 0, "fix": 0, "periodic": 0, "nometa": 0}
    for p in photos:
        m = meta(p)
        since += 1
        why = None
        if m is None:
            why = "nometa"
        elif last is None:
            why = "first"
        elif "fix" in m or "fix" in str(m.get("note", "")):
            why = "fix"
        elif not same_darts(m.get("darts", []), last.get("darts", []), args.tol):
            why = "changed"
        elif since >= args.keep_every:
            why = "periodic"
        if why:
            shutil.copy2(p, out / p.name)
            kept[why] += 1
            since = 0
            if m is not None:
                last = m
    print(f"{len(photos)} photos -> {sum(kept.values())} kept: {kept}")


if __name__ == "__main__":
    main()
