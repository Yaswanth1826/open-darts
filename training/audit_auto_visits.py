"""Audit standalone phone logs or session folders with their original captures."""
import argparse
from collections import Counter
import json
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
        event = re.search(r"(?:miss|score) review (proposed|applied|reverted)\b.*? first=(\d+)\b", line)
        if not event:
            continue
        kind, first = event.groups()
        if kind == "applied":
            kind = "automatic" if "automatic=true" in line else "confirmed"
        if kind == "proposed" and "strong=true" in line:
            seen.add(("strong", first))
        seen.add((kind, first))
    return Counter(kind for kind, _ in seen)


def decisions(lines):
    """Keep distinct same-frame darts. Link callbacks only on exact first time and hit."""
    events = []
    pending = None
    for line in lines:
        if "tracker=" in line and "model=" in line:
            pending = None
        if "auto5 game id=" in line:
            pending = dict(re.findall(r"(\w+)=([^\s]+)", line.split("auto5 game ", 1)[1]))
            pending["event"] = "tip"
            events.append(pending)
        elif "score-delivered " in line:
            delivery = line.split("score-delivered ", 1)[1]
            fields = dict(re.findall(r"(\w+)=([^\s]+)", delivery))
            if (pending and fields.get("first") == pending.get("first") and
                    delivery.split(" ", 1)[0] == pending.get("hit")):
                pending.update({key: fields[key] for key in ("session", "video", "frameAt", "onset")
                                if key in fields})
            pending = None
        else:
            for prefix, kind in (("auto5 pull callback ", "pull"), ("camera deferred pull ", "deferred_pull"),
                                 ("auto5 pull retry ", "pull_retry"), ("auto5 clear help ", "clear_help"),
                                 ("manual board clear ", "manual_clear"),
                                 ("auto5 manual next ", "manual_next"),
                                 ("auto5 correction ", "correction"),
                                 ("score review proposed=", "score_review"),
                                 ("score review applied=", "score_edit"),
                                 ("score review reverted=", "score_revert"),
                                 ("auto5 close shaft ", "overlap_hint"),
                                 ("auto5 close reveal ", "overlap_tip"),
                                 ("auto5 reveal first=", "reveal_edit")):
                if prefix in line:
                    fields = dict(re.findall(r"(\w+)=([^\s]+)", line[line.index(prefix):]))
                    events.append(dict(event=kind, **fields))
                    pending = None
                    break
    return events


def audit(folder, timeline=None):
    logs = [folder] if folder.is_file() else list(folder.glob("dartnet_log*.txt"))
    if len(logs) != 1:
        raise ValueError(f"{folder} needs a single dartnet_log*.txt covering just these games")
    lines = logs[0].read_text(encoding="utf-8-sig").splitlines()
    if not lines:
        raise ValueError(f"{logs[0]} is empty")
    print(folder, lines[0][:19], lines[-1][:19])
    if folder.is_dir():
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
    print("score reviews by first-seen time", dict(miss_reviews(lines)))
    events = decisions(lines)
    corrections = [(e["was"], e["now"]) for e in events if e["event"] == "correction" and "was" in e and "now" in e]
    if corrections:
        print("logged edits", dict(Counter(corrections)))
    print("handover events", dict(Counter(e["event"] for e in events if e["event"] in
                                         {"pull", "pull_retry", "clear_help", "manual_clear", "manual_next"})))
    print("close overlaps", dict(Counter(e["event"] for e in events if e["event"].startswith("overlap_"))))
    tips = [e for e in events if e["event"] == "tip"]
    if tips:
        print("game decisions", dict(Counter(e.get("result") for e in tips)))
        delays = [int(e["at"]) - int(e["first"]) for e in tips if e.get("result") == "SCORED"
                  and e.get("at", "").isdigit() and e.get("first", "").isdigit()]
        stats("first mark to accepted score", [t for t in delays if t >= 0])
    else:
        print("game acceptance unknown for this log")
    print("visible pair confirmations", sum("auto5 visible pair " in line for line in lines))
    if timeline:
        with timeline.open("x", encoding="utf-8") as file:
            for event in events:
                print(json.dumps(event), file=file)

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
    parser.add_argument("sessions", type=Path, nargs="+")
    parser.add_argument("--timeline", type=Path, help="write camera decisions, corrections and pulls as private JSONL")
    args = parser.parse_args()
    if args.timeline and len(args.sessions) != 1:
        parser.error("--timeline takes one log file or session folder")
    for session in args.sessions:
        audit(session, args.timeline)
