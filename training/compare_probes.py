"""Build a read-only local viewer for Personal detections on identical phone crops."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
from urllib.parse import quote


def unmatched(left, right, score=.35, other=.35):
    return any(s >= score and not any(t >= other and (x-u)**2 + (y-v)**2 <= 25
                                      for u, v, t in right) for x, y, s in left)


def compare(row, output):
    path = Path(row["path"])
    if path.suffix.lower() != ".png" or not path.is_file():
        raise ValueError(f"Original PNG required {path}")
    phone, cpu = row["phoneTips"], row["cpuTips"]
    a, b = unmatched(phone, cpu), unmatched(cpu, phone)
    flags = {
        "disagree": a or b,
        "phone": a, "cpu": b,
        "emptyPhone": not phone and any(s > .85 for _, _, s in cpu),
        "emptyCpu": not cpu and any(s > .85 for _, _, s in phone),
        "rawVerified": row.get("rawTipsMatch") is True,
    }
    source = quote(Path(os.path.relpath(path, output.parent)).as_posix())
    return dict(src=source, mode=path.stem.split("-")[0], name=path.name, time=row["time"],
                mirrored=row.get("mirrored"), phone=phone, cpu=cpu, flags=flags, manual=row.get("manual"))


def build(records, output, focus=None):
    rows = [compare(row, output) for row in records]
    if not rows:
        raise ValueError("No replay results")
    rows.sort(key=lambda r: (r["time"] != focus, not r["flags"]["emptyPhone"],
                             not r["flags"]["disagree"], r["time"]))
    counts = Counter(k for row in rows for k, v in row["flags"].items() if v)
    template = Path(__file__).with_name("compare_probes.html").read_text(encoding="utf-8")
    data = json.dumps(rows, allow_nan=False, separators=(",", ":")).replace("<", "\\u003c")
    output.write_text(template.replace("/*REPLAY_DATA*/[]", data), encoding="utf-8")
    return dict(frames=len(rows), **counts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jsonl", type=Path, help="replay_auto3.py --jsonl output")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--focus", type=int, help="Start with the selected frame timestamp")
    args = parser.parse_args()
    with args.jsonl.open(encoding="utf-8") as file:
        print(json.dumps(build(map(json.loads, file), args.out, args.focus)))
