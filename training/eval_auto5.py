"""Auto 4 vs 5 on paired boards with fixed Personal outputs and repeated after-frames."""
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


def run(args):
    nets = {640: load_net(ASSETS / "shaft_auto4.tflite"), 160: load_net(ASSETS / "shaft_auto3.tflite")}
    counts = Counter()
    timing = {160: [], 640: []}
    runner = Path(__file__).with_name("Auto5Replay.java")
    with subprocess.Popen([args.java, "-Xmx512m", "-cp", args.classpath, str(runner)],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as proc, args.out.open("w") as out:
        for line in (args.folder / "pairs.jsonl").read_text().splitlines():
            row = json.loads(line)
            points = marks(row)
            with np.load(args.folder / (row["key"] + ".npz")) as data:
                before, after = data["before"], data["after"]
            proc.stdin.write(bytes([len(row["old"])]))
            for point in row["old"]:
                proc.stdin.write(struct.pack(">dd", *point))
            proc.stdin.write(struct.pack(">i", len(points)))
            for mark in points:
                proc.stdin.write(struct.pack(">ddf", *mark))
            proc.stdin.write(before.tobytes())
            proc.stdin.write(after.tobytes())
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
                    key = (x, y, side)
                    if key not in cache:
                        pair = np.stack([a[y:y+side, x:x+side] for a in (before, after)], axis=-1)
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
                    _, auto4, _, auto5, action, truth = fields
                    if not row["target"]:
                        truth = "-"
                    label = row["variant"] if row["target"] else "negative"
                    for version, score in enumerate([auto4, auto5], 4):
                        status = "same" if score.split("@")[0] == truth and "," not in score else (
                            "miss" if score == "-" else "other")
                        counts[version, label, status] += 1
                    print(json.dumps(dict(key=row["key"], auto4=auto4, auto5=auto5, truth=truth,
                                          decision=action, calls=calls)), file=out, flush=True)
                    break
                else:
                    raise ValueError(fields)
        proc.stdin.close()
        if proc.wait():
            raise RuntimeError("JVM failed")
    print(counts)
    for side, elapsed in timing.items():
        if elapsed:
            print(side, "desktop ms median and P90", np.percentile(elapsed, [50, 90]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    run(parser.parse_args())
