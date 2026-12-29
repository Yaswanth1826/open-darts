"""Read local Open Darts grayscale bursts. Never extract ZIP paths or promote predictions to labels."""
import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import uuid
import zipfile
import zlib

import cv2
import numpy as np

from prepare_v4 import lines, save


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def read_clip(path):
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        require(3 <= len(names) <= 37 and len(names) == len(set(names)), "member count")
        require(z.getinfo("manifest.json").file_size <= 128 * 1024, "manifest size")
        meta = json.loads(z.read("manifest.json"))
        require(meta["schema"] == "open-darts-sequence-1", "unknown version")
        require(str(uuid.UUID(meta["session"])) == meta["session"], "session id")
        require(meta["mode"] in ("auto4", "auto5", "auto6", "auto7"), "mode")
        require(meta["trigger"] in ("tracking", "motion", "board", "candidate", "score", "removal"), "trigger")
        require(meta["end"] in ("complete", "gap", "closed"), "end")
        w, h = meta["width"], meta["height"]
        require(type(w) is int and type(h) is int and 0 < w <= 2048 and 0 < h <= 2048 and w*h <= 640*480, "shape")
        entries = meta["frames"]
        require(len(entries) + 1 == len(names), "frame count")
        ids = [frame["id"] for frame in entries]
        times = [frame["time"] for frame in entries]
        require(all(type(v) is int for v in ids + times + [meta["at"]]), "integer timestamps")
        require(meta["at"] in times and ids[0] > 0 and all(a < b for a, b in zip(ids, ids[1:])), "frame order")
        require(all(0 < b-a <= 500 for a, b in zip(times, times[1:])), "time gap")
        frames = []
        for entry in entries:
            require(type(entry.get("interrupted")) is bool, "interrupted flag")
            hint = entry.get("hint", {})
            require(isinstance(hint, dict) and isinstance(hint.get("scores", []), list), "hint")
            for points in (entry.get("flow"), hint.get("board")):
                if points is not None:
                    corners = np.asarray(points, dtype=float)
                    require(corners.shape == (4, 2) and np.isfinite(corners).all(), "corners")
            name = str(entry["id"]) + ".y"
            require(z.getinfo(name).file_size == w*h, "frame size")
            frames.append(np.frombuffer(z.read(name), np.uint8).reshape(h, w))
    return meta, frames


def sheet(meta, frames):
    w = 240
    h = max(1, min(320, round(w * meta["height"] / meta["width"])))
    canvas = np.zeros((((len(frames)+3)//4)*(h+23), 4*w, 3), np.uint8)
    for i, (entry, im) in enumerate(zip(meta["frames"], frames)):
        x, y = (i % 4)*w, (i // 4)*(h+23)
        canvas[y:y+h, x:x+w] = cv2.resize(im, (w, h), interpolation=cv2.INTER_AREA)[:, :, None]
        ms = entry["time"] - meta["at"]
        label = f'#{entry["id"]} {ms:+} ms' + (" trigger" if not ms else "")
        cv2.putText(canvas, label, (x+3, y+h+16), cv2.FONT_HERSHEY_SIMPLEX, .43,
                    (40, 200, 255) if not ms else (230, 230, 230), 1, cv2.LINE_AA)
    return canvas


def index(root, out, previews=False):
    photos = defaultdict(list)
    if (out / "photos.jsonl").exists():
        with (out / "photos.jsonl").open(encoding="utf-8") as f:
            for row in map(json.loads, f):
                if row.get("session"):
                    photos[row["session"], row["frame"]].append(row["path"])
    out.mkdir(parents=True, exist_ok=True)
    rows, bad, seen = [], [], set()
    duplicates = 0
    for path in sorted(root.rglob("odseq-*.zip")):
        try:
            meta, frames = read_clip(path)
        except (ValueError, KeyError, TypeError, AttributeError, OSError, RuntimeError,
                OverflowError, zipfile.BadZipFile, zlib.error, EOFError) as e:
            bad.append(dict(path=path.as_posix(), error=str(e)))
            continue
        key = hashlib.sha256(np.stack(frames)).hexdigest()
        if key in seen:
            duplicates += 1
            continue
        seen.add(key)
        session = meta["session"]
        entries = meta["frames"]
        linked = [p for e in entries for p in photos[session, e["id"]]]
        before = meta["at"] - entries[0]["time"]
        after = entries[-1]["time"] - meta["at"]
        row = dict(path=path.as_posix(), session=session, mode=meta["mode"], trigger=meta["trigger"],
                   at=meta["at"], end=meta["end"], frames=len(frames), before_ms=before, after_ms=after,
                   complete_context=before >= 250 and after >= 400, linked_photos=linked, pixels=key,
                   score_hint=any(bool(e.get("hint", {}).get("scores")) for e in entries),
                   tracking_loss=any(e["interrupted"] for e in entries), split="reserve")
        if previews:
            preview = out / "previews" / (key + ".jpg")
            preview.parent.mkdir(exist_ok=True)
            if not cv2.imwrite(str(preview), sheet(meta, frames)):
                raise OSError(preview)
            row["preview"] = preview.as_posix()
        rows.append(row)
    summary = dict(clips=len(rows), sessions=len({r["session"] for r in rows}),
                   without_score_hint=sum(not r["score_hint"] for r in rows),
                   partial_context=sum(not r["complete_context"] for r in rows),
                   triggers=Counter(r["trigger"] for r in rows), duplicates=duplicates, invalid=bad)
    lines(out / "sequences.jsonl", rows)
    save(out / "sequences_summary.json", summary)
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("Screenshots"))
    parser.add_argument("--out", type=Path, default=Path("models/dataset_v4"))
    parser.add_argument("--previews", action="store_true")
    args = parser.parse_args()
    result = index(args.root, args.out, args.previews)
    print(json.dumps(result, indent=2))
    if result["invalid"]:
        raise SystemExit(1)
