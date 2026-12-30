"""Audit one phone log per session folder, with its original training captures."""
import argparse
from collections import Counter
from pathlib import Path
import re
import numpy as np
from from_captures import load_meta


def stats(name, values):
    if values:
        median, p90 = np.percentile(values, [50, 90])
        print(f"{name} n={len(values)} median={median:g}ms p90={p90:g}ms >1s={sum(t > 1000 for t in values)}")


def interruption_causes(lines):
    """Count dispatches, including a combined gap and alignment failure only once."""
    counts = Counter()
    for line in lines:
        if " interrupted video=" not in line:
            continue
        fields = re.search(r"tickGapMs=(null|-?\d+) lostAlignment=(true|false)\b", line)
        if not fields:
            counts["unknown"] += 1
            continue
        gap, lost = fields[1] != "null", fields[2] == "true"
        cause = {(True, True): "both", (True, False): "gap", (False, True): "alignment"}
        counts[cause.get((gap, lost), "unknown")] += 1
    return counts


def miss_reviews(lines):
    """A proposal can reappear and gain strength without a new throw or an edit."""
    seen = set()
    for line in lines:
        event = re.search(r"miss review (proposed|applied|reverted)\b.*? first=(\d+)\b", line)
        if not event:
            continue
        kind, first = event.groups()
        if kind == "applied":
            kind = "automatic" if "automatic=true" in line else "confirmed"
        if kind == "proposed" and "strong=true" in line:
            seen.add(("strong", first))
        seen.add((kind, first))
    return Counter(kind for kind, _ in seen)


def audit(folder):
    logs = list(folder.glob("dartnet_log*.txt"))
    if len(logs) != 1:
        raise ValueError(f"{folder} needs a single dartnet_log*.txt covering just these games")
    lines = logs[0].read_text(encoding="utf-8-sig").splitlines()
    print(folder, lines[0][:19], lines[-1][:19])
    notes = Counter((load_meta(str(p)) or {}).get("note", "") for p in folder.rglob("*.jpg"))
    fixes = Counter({k: n for k, n in notes.items() if k and k.startswith("fix-")})
    print(sum(notes.values()), "jpg", len(list(folder.rglob("*.png"))), "png", sum(fixes.values()), fixes)
    stats("first mark to callback", [int(m[1]) for line in lines if (m := re.search(r"firstSeenToCallbackMs=(\d+)", line))])
    frames = [line for line in lines if "scoring look " in line]
    print("scoring frames", len(frames), "reflected", sum("reflected=true" in line for line in frames))
    warps = [(int(m[1]), int(m[2])) for line in frames if (m := re.search(r"warp (\d+) \(map \+(\d+)", line))]
    stats("warp", [t for t, _ in warps])
    for rebuilt in (True, False):
        stats(f"warp rebuilt={rebuilt}", [t for t, n in warps if bool(n) == rebuilt])
    shafts = [line for line in lines if "auto4 shaft " in line]
    stats("shaft", [int(m[1]) for line in shafts if (m := re.search(r"ms=(\d+)", line))])
    print("eligible", sum("eligible=true" in line for line in shafts),
          "recovered", sum("auto4 recovered " in line for line in lines),
          "interruptions", sum(" interrupted video=" in line for line in lines))

    print("interruption causes", dict(interruption_causes(lines)))
    print("miss reviews by first-seen time", dict(miss_reviews(lines)))

    # Only the tracker's logged observations are available. Times are rounded
    # to seconds. A gap here is not a measurement of physical pull duration.
    longest = 0
    start = new = clear = blank = None
    for line in lines:
        if "look fresh known=3 " in line:
            misses = re.findall(r"unseen\([^)]*misses=(\d+)\)", line)
            if len(misses) == 3:
                age = min(map(int, misses))
                longest = max(longest, age)
                if age == 1:
                    start, new = line[:19], None
                if "new(" in line and new is None:
                    new = age
                if age == 16:
                    print("16 misses", start, "to", line[:19], "first new mark at look", new)
        if "auto5 blank start " in line:
            blank = int(re.search(r"at=(\d+)", line)[1])
        if "auto5 visit cleared " in line:
            clear = blank if "blanks=0 " not in line else None
            blank = None
        if "auto5 pull callback " in line:
            at = int(re.search(r"at=(\d+)", line)[1])
            print(line, "first blank to callback ms", at-clear if clear else "unknown")
            clear = None
    print("maximum common misses for three tracks", longest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folders", type=Path, nargs="+")
    for session in parser.parse_args().folders:
        audit(session)
