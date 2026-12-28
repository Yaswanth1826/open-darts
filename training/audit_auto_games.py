"""Summarize phone callbacks and correction photos in explicit time windows.

The exported debug log can span multiple camera runs. Times are phone-local.
Pass boundaries in chronological order, including an exclusive end. The
intermediate boundaries can be inferred from photos and are not game IDs.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import re

import numpy as np

from from_captures import load_meta


CALLBACK = re.compile(r"score-delivered (\S+) firstSeenToCallbackMs=(\d+)")
CONFIRM = re.compile(r"confirm (\S+) .*?sightings=(\d+) ")
LOOK = re.compile(r"scoring look (\d+) ms: .*?board (\w+) ")
STAMP = re.compile(r"^(\d{4})(\d\d)(\d\d)-(\d\d)(\d\d)(\d\d)-")


def captures(folder):
    for path in sorted(folder.glob("*.jpg")):
        m = STAMP.match(path.name)
        if m:
            stamp = m.expand(r"\1-\2-\3 \4:\5:\6")
            meta = load_meta(path)
            if meta:
                yield stamp, meta


def distribution(values):
    if not values:
        return {"count": 0}
    p50, p90 = np.percentile(values, [50, 90])
    return dict(count=len(values), median_ms=round(float(p50), 1), p90_ms=round(float(p90), 1),
                max_ms=max(values), over_1s=sum(t > 1000 for t in values))


def summarize(lines, photos, start, end):
    """Report observable events separately. A callback is not a verified throw."""
    if start >= end:
        raise ValueError("Window end must follow the start")
    records = [line[20:] for line in lines if start <= line[:19] < end]
    images = [meta for stamp, meta in photos if start <= stamp < end]
    callbacks = [m for record in records if (m := CALLBACK.match(record))]
    confirmations = [m for record in records if (m := CONFIRM.match(record))]
    looks = [m for record in records if (m := LOOK.match(record))]
    sides = Counter()
    corrections = []
    for image in images:
        timing = image.get("timing", "")
        if "auto=true reflected=true" in timing:
            sides["mirrored"] += 1
        elif "auto=true reflected=false" in timing:
            sides["direct"] += 1
        if image.get("fix"):
            fix = image["fix"]
            corrections.append([fix.get("was") or None, fix.get("now") or None])
    return dict(start=start, end_exclusive=end, photos=len(images), auto_frames=dict(sides),
                callbacks=distribution([int(m[2]) for m in callbacks]),
                corrections=corrections,
                confirmations=len(confirmations),
                same_score_sequence=[m[1] for m in confirmations] == [m[1] for m in callbacks],
                sightings=dict(Counter(int(m[2]) for m in confirmations)),
                scoring_frames={state: distribution([int(m[1]) for m in looks if m[2] == state])
                                for state in sorted({m[2] for m in looks})},
                lock_failures=sum(record.startswith("calibration lock failed") for record in records))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("photos", type=Path)
    parser.add_argument("day", help="YYYY-MM-DD as recorded by the phone")
    parser.add_argument("times", nargs="+", help="HH:MM:SS boundaries, same day")
    args = parser.parse_args()
    times = [f"{args.day} {t}" for t in args.times]
    if len(times) < 2 or any(a >= b for a, b in zip(times, times[1:])):
        parser.error("Provide at least two increasing time boundaries")
    lines = args.log.read_text(encoding="utf-8-sig").splitlines()
    photos = list(captures(args.photos))
    windows = [summarize(lines, photos, a, b) for a, b in zip(times, times[1:])]
    print(json.dumps(dict(windows=windows, total=summarize(lines, photos, times[0], times[-1])), indent=2))
