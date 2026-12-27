"""Scores the tracker output of the Kotlin ReplayTest against the reviewed labels in the step2_replay_dump.py JSON.

Usage: step2_replay_score.py JSON_DIR OUT_DIR MODE [MODE ...]
Each reviewed dart is followed through the session as a "track" (same position within 10 mm in consecutive photos). A reported landing is matched to
a track alive within 3 photos and 15 mm. The landing's pixel is read with the REVIEWED corners, so the result isolates detector + tracker from
calibration error, which is analysed separately. Scores use eval_real.score_of (the app's treble 97-105 mapping).
"""
import glob
import math
import os
import sys

import json
import numpy as np

from eval_real import apply, score_of, to_mm_matrix

MATCH_MM = 15.0
SAME_MM = 10.0
ALIVE_PHOTOS = 3
HIDDEN_MM = 40.0
TRACKS = {}


def ring(label):
    return {"D": "double", "T": "treble", "S": "single"}.get(label[0], "bull") if label != "miss" else "miss"


def ring_of(label):
    if label in ("SB", "DB"):
        return "bull"
    return ring(label)


def parse(path):
    rows, info = [], ""
    for line in open(path).read().split("\n"):
        if line.startswith("#"):
            info = line
            continue
        i, jpg, ms, events, known, hand = line.split("|")
        evs = []
        for e in filter(None, events.split(";")):
            f = e.split(",")
            if f[0] == "L":
                evs.append(("L", float(f[1]), float(f[2]), int(f[3]) * 0.6 if len(f) > 3 else 0.0))
            elif f[0] == "M":
                evs.append(("M", float(f[3]), float(f[4]), int(f[5]) * 0.6 if len(f) > 5 else 0.0))
        rows.append((int(i), int(ms), evs))
    return rows, info


def evaluate(json_dir, out_dir, mode):
    stats = {"tracks": 0, "landed": 0, "missed": 0, "phantom": 0, "duplicate": 0, "wrong": 0, "correct": 0,
             "hidden": 0, "hidden_landed": 0, "latency_s": [], "latency_photos": [], "repeats": 0, "looks": 0, "ms": 0}
    per_ring = {k: {"tracks": 0, "correct": 0, "wrong": 0, "missed": 0} for k in ("single", "double", "treble", "bull", "miss")}
    TRACKS[mode] = []
    paths = sorted(glob.glob(os.path.join(json_dir, "*.json")))
    if not paths:
        raise ValueError(f"No replay JSON files in {json_dir}")
    stats["expand"] = None
    for path in paths:
        name = os.path.basename(path).replace(".json", ".txt")
        result = os.path.join(out_dir, mode, name)
        if not os.path.exists(result):
            raise FileNotFoundError(result)
        recs = json.load(open(path))
        rows, info = parse(result)
        if len(rows) != len(recs):
            raise ValueError(f"Incomplete replay in {result}")
        expand = int(dict(part.split("=") for part in info.lstrip("#").split()).get("expand", 1))
        if stats["expand"] not in (None, expand):
            raise ValueError(f"Mixed replay clocks in {mode}")
        stats["expand"] = expand
        for part in info.replace("#", "").split():
            k, v = part.split("=")
            if k in ("repeats", "looks", "ms"):
                stats[k if k != "repeats" else "repeats"] += int(v)
        tracks = []
        for i, r in enumerate(recs):
            mm = apply(to_mm_matrix(r["truth_corners"]), r["truth"]) if r["truth"] else []
            used = set()
            for p in mm:
                best, bd = None, SAME_MM
                for t in tracks:
                    if id(t) in used or t["last"] < i - 2:
                        continue
                    d = math.hypot(p[0] - t["mm"][0], p[1] - t["mm"][1])
                    if d < bd:
                        best, bd = t, d
                if best:
                    best["last"] = i
                    best["n"] += 1
                    used.add(id(best))
                else:
                    t = {"mm": p, "first": i, "last": i, "n": 1, "landed": None, "label": score_of(float(p[0]), float(p[1])), "t0": r["t"]}
                    tracks.append(t)
                    used.add(id(t))
        for t in tracks:
            t["hidden"] = any(o is not t and o["last"] < t["first"] and t["first"] - o["last"] <= ALIVE_PHOTOS and
                              math.hypot(o["mm"][0] - t["mm"][0], o["mm"][1] - t["mm"][1]) <= HIDDEN_MM for o in tracks)
            t["grouped"] = any(o is not t and o["first"] <= t["first"] <= o["last"] and
                               math.dist(o["mm"], t["mm"]) <= HIDDEN_MM for o in tracks)
        for i, ms, evs in rows:
            r = recs[i]
            h = to_mm_matrix(r["truth_corners"])
            for kind, px, py, sub_s in evs:
                x, y = apply(h, [(px, py)])[0]
                best, bd = None, MATCH_MM
                for t in tracks:
                    if t["first"] <= i <= t["last"] + ALIVE_PHOTOS:
                        d = math.hypot(x - t["mm"][0], y - t["mm"][1])
                        if d < bd:
                            best, bd = t, d
                if best is None:
                    stats["phantom"] += 1
                elif best["landed"] is not None:
                    stats["duplicate"] += 1
                else:
                    label = score_of(float(x), float(y))
                    # Synthetic runs advance by 600 ms per look, regardless of the original photo timestamps.
                    time_s = best["t0"] + (i - best["first"]) * expand * 0.6 if expand > 1 else recs[i]["t"]
                    best["landed"] = (i, label, time_s + sub_s)
                    stats["landed"] += 1
        for t in tracks:
            t["session"] = name
            TRACKS.setdefault(mode, []).append(t)
            if t["n"] < 2:
                continue
            stats["tracks"] += 1
            if t["hidden"]:
                stats["hidden"] += 1
            k = ring_of(t["label"])
            if k not in per_ring:
                continue
            per_ring[k]["tracks"] += 1
            if t["landed"] is None:
                stats["missed"] += 1
                per_ring[k]["missed"] += 1
                continue
            if t["hidden"]:
                stats["hidden_landed"] += 1
            stats["latency_s"].append(t["landed"][2] - t["t0"])
            stats["latency_photos"].append(t["landed"][0] - t["first"])
            if t["landed"][1] == t["label"]:
                stats["correct"] += 1
                per_ring[k]["correct"] += 1
            else:
                stats["wrong"] += 1
                per_ring[k]["wrong"] += 1
    return stats, per_ring


def main(json_dir, out_dir, modes):
    print(f"{'mode':14s} tracks correct wrong missed phantom dup | hidden rec | lat med/p90 s, photos med/p90 | repeats/looks")
    detail = {}
    for mode in modes:
        s, pr = evaluate(json_dir, out_dir, mode)
        lat = np.array(s["latency_s"]) if s["latency_s"] else np.zeros(1)
        lp = np.array(s["latency_photos"]) if s["latency_photos"] else np.zeros(1)
        print(f"{mode:14s} {s['tracks']:5d} {s['correct']:7d} {s['wrong']:5d} {s['missed']:6d} {s['phantom']:7d} {s['duplicate']:3d} | "
              f"{s['hidden']:6d} {s['hidden_landed']:3d} | {np.median(lat):.1f}/{np.percentile(lat, 90):.1f}  {np.median(lp):.0f}/{np.percentile(lp, 90):.0f} | {s['repeats']}/{s['looks']}")
        group = [t for t in TRACKS[mode] if t["grouped"] and t["n"] >= 2]
        print(f"  expand={s['expand']}  grouped recovered={sum(t['landed'] is not None for t in group)}/{len(group)}")
        detail[mode] = pr
    print()
    for mode, pr in detail.items():
        print(mode, "  ".join(f"{k}: {v['correct']}/{v['tracks']} ok, {v['wrong']} wrong, {v['missed']} missed" for k, v in pr.items()))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
