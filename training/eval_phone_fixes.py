"""Checks DartNet and the tip refiner against the user's fix entries in a phone dartnet_log.txt.

    python eval_phone_fixes.py dart.pt tip.pt photos_dir dartnet_log.txt [out_dir]
A fix says "this dart was scored `was`, the truth is `now`, the app saw it at (x, y) mm (y up)". The photo taken
in the 40 s before the fix is run through DartNet, the tip nearest the logged spot is refined, and both are scored.
"""
import datetime as dt
import math
import os
import re
import sys

import cv2
import numpy as np
import torch

sys.path.insert(0, os.path.dirname(__file__))
import board_labels as bl  # noqa: E402
import board_model as bm  # noqa: E402
import dart_model as dm  # noqa: E402
import sections  # noqa: E402
import train_tip_refine as tr  # noqa: E402

SIZE = 512


def refine(tip_model, img, to_photo, p_mm):
    o = bl.apply(to_photo, [p_mm])[0][0]
    ex = bl.apply(to_photo, [[p_mm[0] + 1, p_mm[1]]])[0][0]
    ey = bl.apply(to_photo, [[p_mm[0], p_mm[1] + 1]])[0][0]
    s = (math.hypot(*(ex - o)) + math.hypot(*(ey - o))) / 2
    at = np.array(o, float)
    logit = 0.0
    for _ in range(2):
        k = tr.PX_PER_MM / s
        m = np.array([[k, 0, tr.WIN / 2 - k * at[0]], [0, k, tr.WIN / 2 - k * at[1]]], np.float32)
        win = cv2.warpAffine(img, m, (tr.WIN, tr.WIN), flags=cv2.INTER_LINEAR, borderValue=(114, 114, 114))
        x = torch.from_numpy(win).permute(2, 0, 1).float().div(255)[None]
        with torch.no_grad():
            r = tip_model(x)[0].numpy()
        at = at + np.array([r[0], r[1]]) * s
        logit = float(r[2])
    back = bl.apply(np.linalg.inv(to_photo), [at])[0][0]
    return back, logit, s


def name_of(p):
    return str(sections.name_of(int(sections.class_of_mm(np.array([p[0]]), np.array([p[1]]))[0])))


def main():
    dart_ckpt, tip_ckpt, photos, log = sys.argv[1:5]
    out_dir = sys.argv[5] if len(sys.argv) > 5 else None
    names = sections.CLASS_NAMES if hasattr(sections, "CLASS_NAMES") else None
    dn = dm.DartNet()
    dn.load_state_dict(torch.load(dart_ckpt, map_location="cpu")["model"])
    dn.eval()
    tn = tr.TipRefine()
    tn.load_state_dict(torch.load(tip_ckpt, map_location="cpu")["model"])
    tn.eval()
    stamps = []
    for f in sorted(os.listdir(photos)):
        m = re.match(r"(\d{8})-(\d{6})-\d+\.jpg", f)
        if m:
            stamps.append((dt.datetime.strptime(m.group(1) + m.group(2), "%Y%m%d%H%M%S"), f))
    fixes = []
    for line in open(log, encoding="utf-8"):
        m = re.match(r"(\S+ \S+) fix was=(\S+) now=(\S+) seen=\(([-\d.]+),([-\d.]+)\)", line)
        if m and m.group(3) != "-":
            fixes.append((dt.datetime.strptime(m.group(1), "%Y-%m-%d %H:%M:%S"), m.group(2), m.group(3), float(m.group(4)), float(m.group(5))))
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    tally = {"raw": 0, "ref": 0, "n": 0}
    for when, was, truth, sx, sy in fixes:
        cand = [f for t, f in stamps if 0 <= (when - t).total_seconds() <= 40]
        if not cand:
            print(f"{when:%H:%M:%S} {truth}: no photo")
            continue
        best = None
        for f in cand[-4:]:
            img = cv2.imread(os.path.join(photos, f))
            hgt, wid = img.shape[:2]
            lb = bl.letterbox_matrix(wid, hgt, SIZE)
            canvas = cv2.warpPerspective(img, lb, (SIZE, SIZE), borderValue=(114, 114, 114))
            x = torch.from_numpy(cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float().div(255)[None]
            with torch.no_grad():
                out = dn(x)[0]
            mm, cls = bm.decode(out)
            h = bm.fit_homography(mm, cls, SIZE)
            if h is None:
                continue
            to_photo = np.linalg.inv(lb) @ np.linalg.inv(h)
            for tx, ty, sc, _ in dm.decode_tips(out, 0.4, SIZE):
                pm = bl.apply(h, [[tx, ty]])[0][0]
                d = math.hypot(pm[0] - sx, pm[1] + sy)
                if best is None or d < best[0]:
                    best = (d, f, img, to_photo, pm)
        if best is None:
            print(f"{when:%H:%M:%S} {truth}: no tip found")
            continue
        d, f, img, to_photo, pm = best
        back, logit, s = refine(tn, img, to_photo, pm)
        rm = bl.apply(np.linalg.inv(to_photo), [back])[0][0] if False else back
        raw_name, ref_name = name_of(pm), name_of(rm)
        tally["n"] += 1
        tally["raw"] += raw_name == truth
        tally["ref"] += ref_name == truth
        print(f"{when:%H:%M:%S} truth={truth:4s} raw={raw_name:4s} r={math.hypot(*pm):5.1f}  refined={ref_name:4s} r={math.hypot(*rm):5.1f} shift={math.hypot(*(rm - pm)):.1f}mm logit={logit:.1f} px/mm={s:.1f} match={d:.1f}mm {f}")
        if out_dir:
            vis = img.copy()
            q0 = bl.apply(to_photo, [pm])[0][0]
            q1 = bl.apply(to_photo, [rm])[0][0]
            cv2.circle(vis, (int(q0[0]), int(q0[1])), 6, (0, 0, 255), 1)
            cv2.circle(vis, (int(q1[0]), int(q1[1])), 6, (0, 255, 0), 1)
            for r in (6.35, 15.9, 99, 107, 162, 170):
                ang = np.linspace(0, 2 * math.pi, 180)
                q = bl.apply(to_photo, np.stack([r * np.cos(ang), r * np.sin(ang)], 1))[0].astype(np.int32)
                cv2.polylines(vis, [q], True, (0, 255, 255), 1, cv2.LINE_AA)
            cx, cy = int(q1[0]), int(q1[1])
            crop = vis[max(0, cy - 90):cy + 90, max(0, cx - 120):cx + 120]
            cv2.imwrite(os.path.join(out_dir, f"{when:%H%M%S}_{truth}_{raw_name}_{ref_name}.jpg"), cv2.resize(crop, None, fx=3, fy=3, interpolation=cv2.INTER_CUBIC))
    print(tally)


if __name__ == "__main__":
    main()
