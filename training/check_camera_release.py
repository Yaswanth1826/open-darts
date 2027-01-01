"""Score independently reviewed visits and no-throw trials. See auto5_build5.md."""
import argparse
from collections import defaultdict
import json
from pathlib import Path
import re
import statistics

SCORE = re.compile(r"(?:[SDT](?:[1-9]|1[0-9]|20)|25|50|Miss)")


def evaluate(rows):
    seen, builds, stressed = set(), set(), set()
    setups = defaultdict(list)
    clean, clears, delays = [], [], []
    failures = set()
    missed = 0
    for row in rows:
        key = row["id"]
        if not key or key in seen:
            raise ValueError(f"Missing or duplicate review ID {key}")
        seen.add(key)
        builds.add(row["build"])
        phone = row["phone"]
        if not phone or not row["build"] or type(row["stalled"]) is not bool:
            raise ValueError(key)
        if row["stalled"]:
            failures.add("unrecoverable stall")
        if row["kind"] == "idle":
            if type(row["minutes"]) is not int or row["minutes"] < 0:
                raise ValueError(key)
            if row["phantoms"] != 0:
                failures.add("false score during no-throw trial")
            if row["minutes"] >= 30:
                stressed.add(phone)
            continue
        if row["kind"] != "visit" or row["side"] not in ("left", "right"):
            raise ValueError(key)
        setup = (phone, row["board"], row["side"], row["darts"])
        if not all(setup) or any(type(row[k]) is not bool for k in ("unsafe", "intervention", "extra")):
            raise ValueError(key)
        if row["unsafe"]:
            failures.add("unsafe player transition or wrong player")
        expected, first, times = row["expected"], row["first"], row["ms"]
        if not 1 <= len(expected) <= 3 or len(first) != len(expected) or len(times) != len(first):
            raise ValueError(key)
        for truth, actual, ms in zip(expected, first, times):
            if not SCORE.fullmatch(truth) or (actual is not None and not SCORE.fullmatch(actual)):
                raise ValueError(key)
            setups[setup].append(actual == truth)
            missed += actual is None
            if actual == truth:
                if type(ms) is not int or ms < 0:
                    raise ValueError(f"{key} needs impact-to-display timing")
                delays.append(ms)
        clear = row["clear_ms"]
        clean.append(first == expected and clear != -1 and not row["unsafe"] and
                     not row["extra"] and not row["intervention"])
        if clear is not None:
            if type(clear) is not int or clear < -1:
                raise ValueError(key)
            clears.append(0 <= clear <= 1500)
    if len(builds) != 1:
        raise ValueError("Supply reviews for exactly one build")
    phones = {s[0] for s in setups}
    if not phones <= stressed:
        failures.add("missing 30-minute no-throw trial")
    if any(len({s[i] for s in setups}) < minimum for i, minimum in enumerate((3, 2, 2, 5))):
        failures.add("insufficient phone, board, side or dart coverage")
    marks = [ok for group in setups.values() for ok in group]
    if len(marks) < 3000 or len(clears) < 1000:
        failures.add("insufficient throws or handovers")
    if any(sum(group) < .95 * len(group) for group in setups.values()):
        failures.add("setup below 95%")
    if sum(marks) < .98 * len(marks):
        failures.add("overall accuracy below 98%")
    if sum(clean) < .95 * len(clean):
        failures.add("uninterrupted visits below 95%")
    if sum(clears) < .99 * len(clears):
        failures.add("automatic handovers within 1.5 seconds below 99%")
    median = statistics.median(delays) if delays else None
    p90 = sorted(delays)[(9*len(delays)-1)//10] if delays else None
    if not delays or median > 500 or p90 > 900:
        failures.add("missing or slow impact-to-display timing")
    return dict(build=builds.pop(), correct=sum(marks), throws=len(marks), missed=missed,
                clean=sum(clean), visits=len(clean), timely=sum(clears), handovers=len(clears),
                median_ms=median, p90_ms=p90, blockers=sorted(failures),
                setups=[dict(setup=k, correct=sum(v), throws=len(v)) for k, v in sorted(setups.items())])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reviews", type=Path)
    args = parser.parse_args()
    with args.reviews.open(encoding="utf-8-sig") as file:
        report = evaluate(json.loads(line) for line in file if line.strip())
    print(json.dumps(report, indent=2))
    raise SystemExit(bool(report["blockers"]))
