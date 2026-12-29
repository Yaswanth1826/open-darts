"""Exercise VisitProof across a real camera move, using original saved board fits.

Compare each later reviewed photo independently against the same old empty/occupied pair.
This isolates the visual test from detection, timing and the three-look requirement.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import struct
import subprocess

from eval_pulls import flat
from eval_real import apply, to_mm_matrix
from from_captures import load_meta


def send(worker, op, photo, darts):
    meta = load_meta(photo)
    worker.stdin.write(bytes([op, len(darts)]))
    for x, y in [*meta["corners"], *darts]:
        worker.stdin.write(struct.pack(">dd", x, y))
    worker.stdin.write(flat(photo, meta).tobytes())


def replay(worker, empty, occupied, end):
    if not (empty.parent == occupied.parent == end.parent and empty.name < occupied.name < end.name):
        raise ValueError("Choose ordered photos from one session")
    meta = load_meta(occupied)
    old = apply(to_mm_matrix(meta["corners"]), meta["darts"]) * (1, -1)
    if not len(old) or load_meta(empty)["darts"]:
        raise ValueError("Expected an empty reference and scored darts")
    send(worker, 4, empty, [])
    send(worker, 5, occupied, [])
    for photo in sorted(occupied.parent.glob("*.jpg")):
        if not occupied.name < photo.name <= end.name:
            continue
        truth = json.loads(photo.with_suffix(".labels.json").read_bytes())
        if not truth.get("reviewed") or truth.get("skip") or "unsettled" in load_meta(photo)["note"]:
            continue
        send(worker, 6, photo, old)
        worker.stdin.flush()
        remaining, removed, accepted, elapsed = worker.stdout.readline().decode().split()
        yield dict(photo=photo.name, contacts=len(truth["darts"]), remaining=remaining,
                   removed=int(removed), accepted=accepted == "true", desktop_ms=int(elapsed)/1e6)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("empty", "occupied", "end"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    args = parser.parse_args()
    with subprocess.Popen([args.java, "-cp", args.classpath, str(Path(__file__).with_name("PullReplay.java"))],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as w:
        rows = list(replay(w, args.empty, args.occupied, args.end))
        w.stdin.close()
        if w.wait() or not rows:
            raise RuntimeError("No complete replay")
    args.out.write_text(json.dumps(rows, indent=2), encoding="utf-8")
    print(Counter(("occupied" if row["contacts"] else "empty", row["accepted"]) for row in rows))
