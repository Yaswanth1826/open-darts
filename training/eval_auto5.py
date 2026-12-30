"""Compare successive modes from Auto 4 to Auto 7 on paired boards with fixed Personal outputs and repeated after-frames."""
import argparse
from collections import Counter
import json
import math
from pathlib import Path
import struct
import subprocess
import time

import numpy as np
from replay_auto3 import ASSETS, SCALE, load_net, predict


def marks(row):
    # Reproduce TwoPassDetector.read at default thresholds without the optional passes.
    strong = [(x, y, s) for x, y, s in row["marks"] if s >= .35]
    result = strong.copy()
    for x, y, s in row["marks"]:
        if s >= .35 or not strong:
            continue
        u, v, _ = min(strong, key=lambda a: math.hypot(x-a[0], y-a[1]))
        d = math.hypot(x-u, y-v)
        if d > 16*SCALE or d == 0:
            continue
        k = min(1., 6*SCALE/d)
        a, b = u+k*(x-u), v+k*(y-v)
        if all(math.hypot(a-r, b-t) >= .007*640*1.5 for r, t, _ in strong):
            result.append((a, b, s))
    return [(640-x if row["mirror"] else x, y, s) for x, y, s in result]


def report(rows, versions):
    """Use one score per case. Multiple events also count as errors."""
    for version in versions:
        name = f"auto{version}"
        counts = Counter()
        for row in rows:
            outcome = row[name]
            same = "," not in outcome and outcome.split("@")[0] == row["truth"]
            label = row["key"].rsplit("-", 1)[1] if row["truth"] != "-" else "negative"
            status = "correct" if same else "missed" if outcome == "-" else "other"
            counts[label, status] += 1
            if row["mirror"] and label != "negative":
                counts["reflected " + label, status] += 1
        print(name)
        for label in sorted({k for k, _ in counts}):
            print(label, *(f"{status}={counts[label, status]}" for status in ("correct", "missed", "other")))
    for index, version in enumerate(versions):
        calls = Counter(side for row in rows for side in row["calls"][index])
        print(f"Auto {version} requests", dict(calls))


def run(args):
    nets = {640: load_net(ASSETS / "shaft_auto4.tflite"), 160: load_net(ASSETS / "shaft_auto3.tflite")}
    results = []
    timing = {160: [], 640: []}
    runner = Path(__file__).with_name("Auto5Replay.java")
    versions = (6, 7) if args.auto7 else (5, 6) if args.auto6 else (4, 5)
    command = [args.java, "-Xmx512m", "-cp", args.classpath, str(runner)]
    if args.verified:
        versions = (5, "5_verified")
        command.append("--verified")
    elif args.auto7:
        command.append("--auto7")
    elif args.auto6:
        command.append("--auto6")
    with subprocess.Popen(command,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc, args.out.open("w") as out:
        for line in (args.folder / "pairs.jsonl").read_text().splitlines():
            row = json.loads(line)
            if args.late_tip and not row["old"]:
                continue
            if args.idle_shift:
                if row["variant"] != "original":
                    continue
                row["target"] = None
            # Withhold *all* new marks in the dropout run, including weak hints.
            points = ([(320+x*SCALE, 320+y*SCALE, 1.) for x, y in row["old"]]
                      if args.dropout or args.idle_shift else marks(row))
            with np.load(args.folder / (row["key"] + ".npz")) as data:
                before, after = data["before"], data["after"]
            if args.late_tip:
                # The silhouette is present before Personal resolves the second
                # mark. Only the supplied detections change between these looks.
                before = after
            if args.idle_shift:
                # Model residual registration error on a still board, after
                # calibration. No new dart and no new Personal marks.
                shifted = np.pad(before, 2, mode="edge")[4:, :640]
                after = (shifted.astype(np.int16)+8).clip(0, 255).astype(np.uint8)
            proc.stdin.write(bytes([len(row["old"])]))
            for point in row["old"]:
                proc.stdin.write(struct.pack(">dd", *point))
            proc.stdin.write(struct.pack(">i", len(points)))
            for mark in points:
                proc.stdin.write(struct.pack(">ddf", *mark))
            proc.stdin.write(bytes([row["mirror"]]))
            hints = [] if args.dropout or args.idle_shift else [
                ((320-x if row["mirror"] else x-320)/SCALE, (320-y)/SCALE)
                for x, y, score in row["marks"] if .12 <= score < .35]
            proc.stdin.write(struct.pack(">i", len(hints)))
            for hint in hints:
                proc.stdin.write(struct.pack(">dd", *hint))
            if row["mirror"]:
                before, after = before[:, ::-1], after[:, ::-1]
            proc.stdin.write(before.tobytes())
            proc.stdin.write(after.tobytes())
            if row["mirror"]:
                before, after = before[:, ::-1], after[:, ::-1]
            proc.stdin.flush()
            calls = [[], []]
            index = 0
            cache = {}
            while True:
                fields = proc.stdout.readline().decode().split()
                if not fields:
                    raise RuntimeError("JVM stopped")
                if fields[0] == "infer":
                    x, y, side = map(int, fields[1:])
                    calls[index].append(side)
                    pixels = proc.stdout.read(side*side*2) if side == 160 else None
                    key = (x, y, side, pixels)
                    if key not in cache:
                        pair = (np.frombuffer(pixels, dtype=np.uint8).reshape(side, side, 2)
                                if pixels is not None else np.stack((before, after), axis=-1))
                        start = time.perf_counter()
                        cache[key] = predict(nets[side], pair).astype("<f4").tobytes()
                        timing[side].append(1000*(time.perf_counter()-start))
                    proc.stdin.write(cache[key])
                    proc.stdin.flush()
                elif fields[0] == "next":
                    index = 1
                elif fields[0] == "target":
                    x, y = row["target"] or [320, 320]
                    proc.stdin.write(struct.pack(">dd", (x-320)/SCALE, (320-y)/SCALE))
                    proc.stdin.flush()
                elif fields[0] == "result":
                    _, base, _, trial, action, truth = fields
                    if not row["target"]:
                        truth = "-"
                    result = {f"auto{v}": s for v, s in zip(versions, [base, trial])}
                    result.update(key=row["key"], truth=truth, decision=action, calls=calls,
                                  mirror=row["mirror"], dropout=args.dropout, idle_shift=args.idle_shift,
                                  late_tip=args.late_tip)
                    results.append(result)
                    print(json.dumps(result), file=out, flush=True)
                    break
                else:
                    raise ValueError(fields)
        proc.stdin.close()
        if proc.wait():
            raise RuntimeError("JVM failed")
    report(results, versions)
    for side, elapsed in timing.items():
        if elapsed:
            print(side, "desktop ms median and P90", np.percentile(elapsed, [50, 90]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--auto7", action="store_true", help="compare Auto 6 with Auto 7")
    modes.add_argument("--auto6", action="store_true", help="compare Auto 5 with Auto 6")
    modes.add_argument("--verified", action="store_true", help="compare the original Auto 5 with verified Auto 5")
    parser.add_argument("--dropout", action="store_true", help="simulate Personal losing every new mark")
    parser.add_argument("--idle-shift", action="store_true", help="still boards with 2px residual shift and brighter exposure")
    parser.add_argument("--late-tip", action="store_true", help="hold final pixels still while new detections appear beside old darts")
    args = parser.parse_args()
    if args.late_tip and (args.idle_shift or args.dropout):
        parser.error("--late-tip needs the original detections and unshifted final image")
    run(args)
