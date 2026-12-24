"""Turns the JSON written by step2_replay_dump.py into the plain .rp text files read by the Kotlin ReplayTest (replay/src/jvmTest).

One line per photo: jpg_path t_ms w h x0 y0 x1 y1 x2 y2 x3 y3 n  x y score (n times). The corners are the app's own.
Usage: step2_replay_txt.py ROOT JSON_DIR RP_DIR
"""
import glob
import json
import os
import sys


def main(root, json_dir, rp_dir):
    os.makedirs(rp_dir, exist_ok=True)
    for path in sorted(glob.glob(os.path.join(json_dir, "*.json"))):
        lines = []
        for r in json.load(open(path)):
            corners = " ".join(f"{x:.3f} {y:.3f}" for x, y in r["corners"])
            marks = " ".join(f"{d[0]:.3f} {d[1]:.3f} {s:.4f}" for d, s in zip(r["darts"], r["strengths"]))
            jpg = os.path.abspath(os.path.join(root, r["file"])).replace("\\", "/").replace(" ", "%20")
            lines.append(f"{jpg} {round(r['t'] * 1000)} {r['w']} {r['h']} {corners} {len(r['darts'])} {marks}".rstrip())
        open(os.path.join(rp_dir, os.path.basename(path).replace(".json", ".rp")), "w").write("\n".join(lines))


if __name__ == "__main__":
    main(*sys.argv[1:4])
