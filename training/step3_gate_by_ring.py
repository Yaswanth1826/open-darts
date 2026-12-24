"""Step 3: does the score gate (strength < gate needs two sightings) fall harder on doubles and trebles?

For every reviewed dart track (2+ photos) it takes the strength of the detection nearest the dart (reviewed corners) in each photo and reports
per ring how many tracks are gated at the first sighting and how many never reach the gate.

    python step3_gate_by_ring.py ../models/replay [GATE ...]
"""
import glob
import json
import math
import os
import sys

import step2_replay_score as sc


def tracks_with_strength(json_dir):
    out = []
    for path in sorted(glob.glob(os.path.join(json_dir, "*.json"))):
        recs = json.load(open(path))
        tracks = []
        for i, r in enumerate(recs):
            h = sc.to_mm_matrix(r["truth_corners"])
            mm = sc.apply(h, r["truth"]) if r["truth"] else []
            dets = sc.apply(h, [tuple(d) for d in r["darts"]]) if r["darts"] else []
            used = set()
            for p in mm:
                best, bd = None, sc.SAME_MM
                for t in tracks:
                    if id(t) in used or t["last"] < i - 2:
                        continue
                    d = math.hypot(p[0] - t["mm"][0], p[1] - t["mm"][1])
                    if d < bd:
                        best, bd = t, d
                if best is None:
                    best = {"mm": p, "first": i, "last": i, "n": 0, "s": []}
                    tracks.append(best)
                best["last"] = i
                best["n"] += 1
                used.add(id(best))
                near = 0.0
                for q, s in zip(dets, r["strengths"]):
                    if math.hypot(q[0] - p[0], q[1] - p[1]) <= sc.MATCH_MM:
                        near = max(near, s)
                best["s"].append(near)
        for t in tracks:
            t["label"] = sc.score_of(float(t["mm"][0]), float(t["mm"][1]))
            if t["n"] >= 2:
                out.append(t)
    return out


def main(json_dir, gates):
    tracks = tracks_with_strength(json_dir)
    for gate in gates:
        print(f"gate {gate}")
        for k in ("single", "double", "treble", "bull"):
            ts = [t for t in tracks if sc.ring_of(t["label"]) == k]
            if not ts:
                continue
            first = [t["s"][0] for t in ts]
            peak = [max(t["s"]) for t in ts]
            undetected = sum(1 for p in peak if p == 0.0)
            gated = sum(1 for s in first if 0 < s < gate)
            never = sum(1 for p in peak if 0 < p < gate)
            med = sorted(first)[len(first) // 2]
            print(f"  {k:7s} tracks {len(ts):5d} undetected {undetected:4d} gated@first {gated:4d} ({100 * gated / len(ts):.1f}%) never>=gate {never:4d} ({100 * never / len(ts):.1f}%) median first {med:.2f}")


if __name__ == "__main__":
    main(sys.argv[1], [float(g) for g in sys.argv[2:]] or [0.8])
