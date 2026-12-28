"""Compare single-frame and temporal contact scoring using the same previous visit.

Only for registered board pairs with at most one arrival. Positions of earlier
darts come from the reference labels. Current labels only enter scoring and the
construction of synthetic stress inputs. These are offline research diagnostics.
"""
import argparse
from collections import Counter
import json
import math
from pathlib import Path
import zipfile

import cv2
import numpy as np
import torch

from audit_camera_side import horizontal_ratio
from contact_pairs import label_points, pairs
from eval_contact_mask import RADII, detect, obscure_contact
import eval_real as ev
from eval_shaft import mm, metrics, predict
from shaft_data import SIDE, pixel, read
from shaft_detect import load_net
from shaft_depth import insert_deeper
from train_shaft import shaft_direction


def select(old, marks, hit):
    """Use a shaft correction only when the direct estimate lies up the barrel.

    The inputs are independent of the evaluation mask size and current labels.
    All spatial tests below are in millimetres on the flattened board.
    """
    def new(point):
        return math.hypot(*point) <= 202 and all(math.dist(point, prev) > 5 for prev in old)

    if len(old) >= 3:
        return None, None, "full"
    mark = max((m for m in marks if m[0] >= ev.DART_SCORE and new(m[1:])), default=None)
    direct = list(mark[1:]) if mark else None
    if not hit or hit["support"] < 8 or hit["shaft"] < 1.5 or hit["axis"] is None:
        return direct, direct, "direct"
    contact = mm(hit["xy"])
    if not new(contact):
        return direct, direct, "existing"
    if direct is None:
        if hit["support"] >= 12:
            return None, contact.tolist(), "recovered"
        return None, None, "uncertain"
    delta = np.asarray(direct) - contact
    axis = np.asarray(hit["axis"])
    along = delta @ axis
    across = abs(delta[0]*axis[1] - delta[1]*axis[0])
    if 4 <= along <= 15 and across <= 3 and hit["support"] >= 10:
        return direct, contact.tolist(), "shaft"
    return direct, direct, "direct"


def evaluate(temporal, proposals):
    rows = []
    for row in temporal:
        i, r = row["i"], row["radius"]
        old, marks = proposals[i, r]
        direct, fused, decision = select(old, marks, row["combined"])

        def as_hit(xy):
            return dict(xy=pixel(xy).tolist(), support=1.) if xy is not None else None

        rows.append(dict(row, direct=as_hit(direct), fused=as_hit(fused), decision=decision))
    for key in ("direct", "fused"):
        print(key, metrics(rows, key, .5))
    for r in sorted({row["radius"] for row in rows if row["point"] is not None}):
        print(r, Counter(row["decision"] for row in rows if row["radius"] == r and row["point"] is not None))
    return rows


def opposite(archive, name):
    labels = name.replace("images/", "labels/").replace("_flat0.jpg", "_whole.txt")
    lines = [line.split() for line in archive.read(labels).splitlines()]
    points = {int(cls): [float(x)*SIDE, float(y)*SIDE] for cls, x, y, *_ in lines}
    return horizontal_ratio([points[i] for i in range(1, 5)]) > 1.04


def propose(net, image, mirror):
    if not mirror:
        return detect(net, image)
    return [(score, -x - 1 / ev.MM_TO_FLAT, y) for score, x, y in detect(net, cv2.flip(image, 1))]


def replay(source, split, personal, temporal, side_aware, depth_only=False):
    proposals = {}
    examples = []
    decisions = Counter()
    for i, (ref, name, _, point) in enumerate(pairs(source, split)):
        old = label_points(source, ref)
        mirror = side_aware and opposite(source, name)
        decisions[mirror] += 1
        a, b = read(source, ref), read(source, name)
        color = cv2.imdecode(np.frombuffer(source.read(name), np.uint8), cv2.IMREAD_COLOR)
        rgb = cv2.cvtColor(color, cv2.COLOR_BGR2RGB)
        if point is not None:
            color = cv2.imdecode(np.frombuffer(source.read(ref), np.uint8), cv2.IMREAD_COLOR)
            previous = cv2.cvtColor(color, cv2.COLOR_BGR2RGB)
        conditions = (-10,) if depth_only else RADII
        for radius in conditions if point is not None else (0,):
            if radius < 0:
                axis = shaft_direction((a, b), pixel(point))
                current = insert_deeper((previous, rgb), pixel(point), axis, -radius, grey=(a, b))
                view = insert_deeper((a, b), pixel(point), axis, -radius)
            else:
                current = obscure_contact(previous, rgb, point, radius) if radius else rgb
                view = obscure_contact(a, b, point, radius) if radius else b
            proposals[i, radius] = old, propose(personal, current, mirror)
            target = pixel(point).tolist() if point is not None else None
            examples.append((i, radius, target, np.stack((a, view))))
        if i % 50 == 0:
            print("pairs", i, flush=True)
    print("personal mirror", decisions)
    return evaluate(predict(temporal, examples), proposals)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("--archive", type=Path, default=Path("training/my_photos_all.zip"))
    parser.add_argument("--model", type=Path, default=Path("app/src/debug/assets/dartnet_personal.tflite"))
    parser.add_argument("--split", choices=("val", "test"), default="val")
    parser.add_argument("--side-aware", action="store_true")
    parser.add_argument("--depth-only", action="store_true", help="Run deeper insertion and all negatives")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    torch.set_num_threads(3)
    ev.WEAK = True
    with zipfile.ZipFile(args.archive) as source:
        result = replay(source, args.split, ev.Net(str(args.model)), load_net(args.checkpoint),
                        args.side_aware, args.depth_only)
    with args.out.open("x") as f:
        json.dump(result, f)
