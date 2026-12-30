"""Build a private, offline review of indexed phone clips and optional game decisions."""
import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path

import cv2
import numpy as np

from sequence_v4 import read_clip, require


def rows(path):
    with path.open(encoding="utf-8-sig") as file:
        for line in file:
            if line.strip():
                yield json.loads(line)


def build(index, out, timeline=None):
    decisions = defaultdict(list)
    total = 0
    for event in rows(timeline) if timeline else ():
        if event.get("event", "tip") != "tip":
            continue
        total += 1
        key = tuple(str(event.get(k)) for k in ("session", "video", "frameAt"))
        decisions[key].append({k: event[k] for k in ("id", "player", "result", "hit", "before", "after",
                                                       "first", "at", "newImpact") if k in event})
    out.mkdir(parents=True, exist_ok=False)
    (out / "frames").mkdir()
    clips, frames, signatures = [], {}, {}
    matched = 0
    for row in sorted(rows(index), key=lambda r: (r["session"], r["at"])):
        meta, planes = read_clip(Path(row["path"]))
        session = meta["session"]
        require(session == row["session"] and meta["at"] == row["at"] and
                hashlib.sha256(np.stack(planes)).hexdigest() == row["pixels"], "clip differs from index")
        clip = dict(session=session, at=meta["at"], trigger=meta["trigger"], frames=[])
        for info, plane in zip(meta["frames"], planes):
            number, time = info["id"], info["time"]
            key = f"{session}-{number}"
            clip["frames"].append(key)
            signature = (time, plane.shape, hashlib.sha256(plane).digest())
            if key in frames:
                require(signatures[key] == signature, "conflicting overlapping frames")
            else:
                signatures[key] = signature
                events = decisions[session, str(number), str(time)]
                matched += len(events)
                frames[key] = dict(id=number, time=time, interrupted=info["interrupted"], decisions=events)
                ok, png = cv2.imencode(".png", plane, [cv2.IMWRITE_PNG_COMPRESSION, 1])
                require(ok, "frame encoding failed")
                (out / "frames" / (key + ".png")).write_bytes(png.tobytes())
            # A later overlapping window may contain a completion hint.
            if "hint" in info:
                frames[key]["hint"] = {k: v for k, v in info["hint"].items()
                                       if k in ("scores", "removed", "hand", "reflected")}
        clips.append(clip)
    require(clips, "empty sequence index")
    data = json.dumps(dict(clips=clips, frames=frames), separators=(",", ":"), allow_nan=False)
    page = Path(__file__).with_name("review_sequences.html").read_text(encoding="utf-8")
    (out / "index.html").write_text(page.replace("__CLIP_DATA__", data.replace("<", "\\u003c")), encoding="utf-8")
    return dict(clips=len(clips), frames=len(frames), overlaps=sum(len(c["frames"]) for c in clips) - len(frames),
                linked_decisions=matched, unmatched_decisions=total - matched)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--index", type=Path, required=True, help="sequences.jsonl created by sequence_v4.py")
    parser.add_argument("--out", type=Path, required=True, help="new local folder under models")
    parser.add_argument("--timeline", type=Path, help="JSONL from audit_auto_visits.py")
    args = parser.parse_args()
    print(json.dumps(build(args.index, args.out, args.timeline)))
