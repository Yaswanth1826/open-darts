"""Step 2a: per-photo detector output for a chronological tracker replay (inference only, no training).

For every reviewed gameplay photo from FROM_DATE on (unique timestamps, sessions split at gaps over SESSION_GAP_S) this writes what the app's
TwoPassDetector would hand to the tracker: the app's own corners (BoardNet in the app), the flattened-board dart marks with their scores
(sure marks, weak marks next to a sure one, and the zoom pass, which is stateful across the session like the app's), plus the reviewed truth.
The far pass (beyond 215 mm) is not emulated. The Kotlin replay (core/src/jvmTest ReplayTest) feeds these through the real MlDartTracker.

    python step2_replay_dump.py ../Screenshots ../models/replay SHARD NSHARDS
"""
import json
import math
import os
import re
import sys
import datetime as dt

import cv2
import numpy as np

import eval_real as er
from from_captures import labels_path, load_meta, SIZE, flat_corners

YOLOX = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "dartnet.tflite")
FROM_DATE = "20261210"
SESSION_GAP_S = 60.0
ZOOM_SCORE = 0.6
ZOOM_REACH_MM = 16.0
SAME_SHARE = 3.0 * er.MM_TO_FLAT  # flat pixels
SEP = 0.007 * SIZE * 1.5


def listing(root):
    seen = {}
    for d in ("TrainingV3", "Training"):
        folder = os.path.join(root, d)
        if not os.path.isdir(folder):
            continue
        for f in sorted(os.listdir(folder)):
            m = re.match(r"(\d{8})-(\d{6})-(\d{3})", f)
            if not m or m.group(1) < FROM_DATE or not f.lower().endswith(".jpg"):
                continue
            key = m.group(0)
            if key in seen and not f.endswith("-fix.jpg"):
                continue
            path = os.path.join(folder, f)
            if not os.path.exists(labels_path(path)):
                continue
            seen[key] = path
    out = []
    for key in sorted(seen):
        t = dt.datetime.strptime(key[:15], "%Y%m%d-%H%M%S") + dt.timedelta(milliseconds=int(key[16:]))
        out.append((t.timestamp(), seen[key]))
    return out


def sessions(items):
    runs, cur = [], []
    for t, p in items:
        if cur and t - cur[-1][0] > SESSION_GAP_S:
            runs.append(cur)
            cur = []
        cur.append((t, p))
    if cur:
        runs.append(cur)
    return runs


class Zoom:
    """TwoPassDetector.zoomedMarks: one new dart is magnified per look, the marks are kept while the dart stays."""

    def __init__(self, net):
        self.net = net
        self.kept = []  # (dart xy, marks)

    def marks(self, flat, sure):
        same = lambda a, b: math.hypot(a[0] - b[0], a[1] - b[1]) < SAME_SHARE
        self.kept = [z for z in self.kept if any(same(s, z[0]) for s in sure)]
        fresh = next((s for s in sure if not any(same(s, z[0]) for z in self.kept)), None)
        if fresh is not None:
            self.kept.append((fresh, self.around(flat, fresh, sure)))
        return [m for z in self.kept for m in z[1] if not any(math.hypot(s[0] - m[0], s[1] - m[1]) < SEP for s in sure)]

    def around(self, flat, dart, sure):
        side = SIZE // 2
        cx = min(max(dart[0], side / 2), SIZE - side / 2)
        cy = min(max(dart[1], side / 2), SIZE - side / 2)
        x0, y0 = int(round(cx - side / 2)), int(round(cy - side / 2))
        crop = cv2.resize(flat[y0:y0 + side, x0:x0 + side], (SIZE, SIZE), interpolation=cv2.INTER_LINEAR)
        found = []
        for c, s, x, y in self.net.run(crop):
            if c != 0 or s < ZOOM_SCORE:
                continue
            m = (x0 + x / SIZE * side, y0 + y / SIZE * side)
            if math.hypot(m[0] - dart[0], m[1] - dart[1]) > ZOOM_REACH_MM * er.MM_TO_FLAT:
                continue
            if not any(math.hypot(o[0] - m[0], o[1] - m[1]) < SEP for o in list(sure) + [(f[0], f[1]) for f in found]):
                found.append((m[0], m[1], s))
        return found


def weak_with_scores(found, sure):
    """TwoPassDetector.closeToSure with the mark's own score: weak marks beside a sure dart, pulled to at most WEAK_PULL_MM from it."""
    reach, pull = er.WEAK_REACH_MM * er.MM_TO_FLAT, er.WEAK_PULL_MM * er.MM_TO_FLAT
    out = []
    for c, s, x, y in found:
        if c != 0 or not (er.WEAK_MIN <= s < er.DART_SCORE) or not sure:
            continue
        near = min(sure, key=lambda a: math.hypot(a[0] - x, a[1] - y))
        gap = math.hypot(near[0] - x, near[1] - y)
        if gap > reach:
            continue
        k = pull / gap if gap > pull else 1.0
        m = (near[0] + (x - near[0]) * k, near[1] + (y - near[1]) * k)
        if not any(math.hypot(a[0] - m[0], a[1] - m[1]) < SEP for a in sure):
            out.append((m[0], m[1], s))
    return out


def look(net, zoom, rgb, corners):
    flat_to_frame = cv2.getPerspectiveTransform(flat_corners(), np.float32(corners))
    flat = cv2.warpPerspective(rgb, flat_to_frame, (SIZE, SIZE), flags=cv2.WARP_INVERSE_MAP | cv2.INTER_LINEAR, borderValue=(er.PAD,) * 3)
    er.WEAK = True
    found = net.run(flat)
    sure3 = [(x, y, s) for c, s, x, y in found if c == 0 and s >= er.DART_SCORE]
    sure = [(x, y) for x, y, _ in sure3]
    marks = sure3 + zoom.marks(flat, sure) + weak_with_scores(found, sure)
    marks.sort(key=lambda m: -m[2])
    out = []
    for x, y, s in marks:
        v = flat_to_frame @ np.array([x, y, 1.0])
        out.append(((float(v[0] / v[2]), float(v[1] / v[2])), float(s)))
    return out


def main(root, out_dir, shard, n_shards):
    os.makedirs(out_dir, exist_ok=True)
    net = er.Net(YOLOX)
    runs = sessions(listing(root))
    mine = [r for i, r in enumerate(runs) if i % n_shards == shard]
    for run in mine:
        name = os.path.basename(run[0][1])[:15]
        path = os.path.join(out_dir, name + ".json")
        if os.path.exists(path):
            continue
        zoom = Zoom(net)
        recs = []
        for t, p in run:
            meta = load_meta(p)
            lab = json.load(open(labels_path(p)))
            if len(meta.get("corners", [])) != 4 or len(lab.get("corners", [])) != 4 or not lab.get("reviewed"):
                continue
            rgb = cv2.cvtColor(cv2.imread(p), cv2.COLOR_BGR2RGB)
            marks = look(net, zoom, rgb, meta["corners"])
            recs.append({
                "file": os.path.relpath(p, root), "t": t, "w": rgb.shape[1], "h": rgb.shape[0], "corners": meta["corners"],
                "darts": [list(m[0]) for m in marks], "strengths": [m[1] for m in marks],
                "truth_corners": lab["corners"], "truth": lab.get("darts", []), "app": meta.get("darts", []), "fix": meta.get("fix"),
            })
        json.dump(recs, open(path, "w"))
        print(shard, name, len(recs), flush=True)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]))
