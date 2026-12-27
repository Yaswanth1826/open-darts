"""Step 1 of the wire-calibration analysis: finds the physical wires in a sample of reviewed photos and stores the landmarks.

    python -m wirecal.wire_run SETUPS.json OUT.json [--per-session 6] [--procs 6]
"""
import argparse
import json
import multiprocessing as mp
import random

import cv2
import numpy as np

from . import wire_geom as G
from . import wire_measure as M
from from_captures import load_meta


def work(args):
    path, sid = args
    lab = json.load(open(path[:-4] + ".labels.json"))
    corners = np.array(lab["corners"], float)
    img = cv2.imread(path)
    if img is None:
        return None
    H0 = G.board_to_image(corners)
    meta = load_meta(path)
    app = meta["corners"] if meta and len(meta.get("corners", [])) == 4 else None
    ob, ppm = G.obliqueness(H0)
    lm = M.detect(img, H0)
    return {"file": path, "session": sid, "corners": corners.tolist(), "app_corners": app, "oblique": ob, "ppm": ppm,
            "near": G.near_direction(H0).tolist(), "landmarks": lm, "darts": lab.get("darts", [])}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("setups")
    ap.add_argument("out")
    ap.add_argument("--per-session", type=int, default=6)
    ap.add_argument("--procs", type=int, default=6)
    ap.add_argument("--min-session", type=int, default=5)
    a = ap.parse_args()
    rng = random.Random(7)
    jobs = []
    for s in json.load(open(a.setups)):
        if s["n"] < a.min_session or s["ppm"] < 1.0:
            continue
        files = s["files"]
        k = min(len(files), a.per_session)
        idx = sorted(rng.sample(range(len(files)), k))
        jobs += [(files[i], s["id"]) for i in idx]
    print(len(jobs), "photos")
    with mp.Pool(a.procs) as pool:
        res = [r for r in pool.imap(work, jobs, chunksize=2) if r]
    json.dump(res, open(a.out, "w"))
    print("saved", len(res), "photos,", sum(len(r["landmarks"]) for r in res), "landmarks")


if __name__ == "__main__":
    main()
