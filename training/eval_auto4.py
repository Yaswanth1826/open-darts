"""Stress the independent Auto 4 proposal without any new Personal mark.

Feed labelled previous marks, registered board pairs and CPU TFLite outputs to
the production Kotlin gate. Repeat each after-image to exercise the two-look
logic. These are eligibility counts, not continuous video or callback accuracy.
"""
import argparse
from collections import Counter
import json
from pathlib import Path
import struct
import subprocess
import time

import numpy as np

from eval_contact_mask import obscure_contact
from replay_auto3 import ASSETS, SCALE, load_net, predict


def evaluate(folder, java, classpath, personal):
    net = load_net(ASSETS / "shaft_auto4.tflite")
    runner = Path(__file__).with_name("Auto4Replay.java")
    elapsed = []
    with subprocess.Popen([java, "-cp", classpath, str(runner)], stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as proc:
        for split in ("val", "test"):
            data = np.load(folder / f"{split}.npy", mmap_mode="r")
            records = json.loads((folder / f"{split}.json").read_text())
            counts = Counter()
            missed = Counter()
            saved = {}
            if personal:
                predictions = json.loads(personal[0 if split == "val" else 1].read_text())
                for prediction in predictions:
                    i = prediction["i"]
                    assert records[i]["target"] == prediction["point"], "Mismatched pair indices"
                    saved[i, prediction["radius"]] = prediction["direct"]
            for i, (row, (before, original)) in enumerate(zip(records, data, strict=True)):
                target = row["target"]
                xy = (np.array(target) - 320) / SCALE if target else [0, 0]
                for mask in ((0, 10) if target else (0,)):
                    after = obscure_contact(before, original, xy, mask) if mask else original
                    pair = np.stack((before, after), axis=-1)
                    start = time.perf_counter()
                    raw = predict(net, pair)
                    elapsed.append(1000*(time.perf_counter() - start))
                    proc.stdin.write(bytes([len(row["old"])]))
                    for point in row["old"]:
                        proc.stdin.write(struct.pack(">dd", *point))
                    proc.stdin.write(before.tobytes())
                    proc.stdin.write(after.tobytes())
                    proc.stdin.write(raw.astype("<f4").tobytes())
                    proc.stdin.write(struct.pack(">dd", xy[0], -xy[1]))
                    proc.stdin.flush()
                    decision = proc.stdout.readline().decode().strip()
                    if decision not in ("skip", "same", "other"):
                        raise RuntimeError(f"Bad JVM reply {decision}")
                    counts[(row["kind"], mask, decision if target or decision == "skip" else "false")] += 1
                    if saved and target and saved[i, mask] is None:
                        missed[mask, decision] += 1
            print(split, counts, flush=True)
            if saved:
                print(split, "previously missed arrivals", missed, flush=True)
        proc.stdin.close()
        if proc.wait():
            raise RuntimeError("JVM replay failed")
    print("Desktop CPU inference median and P90 ms", np.percentile(elapsed, [50, 90]))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--java", default="java")
    parser.add_argument("--classpath", required=True)
    parser.add_argument("--personal", type=Path, nargs=2, metavar=("VAL", "TEST"))
    args = parser.parse_args()
    evaluate(args.folder, args.java, args.classpath, args.personal)
