"""Item 6: do the corrected geometries change real scores? Uses replay 'fix' entries where the player stated the score (fix.now) and the tip pixel (fix.nowPixel)."""
import glob
import json
import os

import cv2
import numpy as np

import sections as S
from . import wire_calib as W
from . import wire_geom as G
from . import wire_measure as M

SEC = S.SECTORS


def score(u, rings):
    x, y = float(u[0]), float(u[1])
    r = float(np.hypot(x, y))
    if r <= rings[0]:
        return "DB"
    if r <= rings[1]:
        return "SB"
    if r > rings[5]:
        return "miss"
    sec = SEC[int(((np.degrees(np.arctan2(x, -y)) + 9) % 360) // 18)]
    if r <= rings[2]:
        return f"S{sec}"
    if r <= rings[3]:
        return f"T{sec}"
    if r <= rings[4]:
        return f"S{sec}"
    return f"D{sec}"


def margin(u, rings):
    r = float(np.hypot(u[0], u[1]))
    m = min(abs(r - R) for R in rings)
    if r > rings[1]:
        off = (np.degrees(np.arctan2(u[0], -u[1])) + 9) % 18
        m = min(m, min(off, 18 - off) * np.pi / 180 * r)
    return m


estimates = json.load(open("../models/wirecal/ring_estimates.json"))
ringsC = np.median([v["rings"] for v in estimates.values()], axis=0)
ringsC[5] = 170.0
print("radii used for C:", np.round(ringsC, 2))

rows = []
for f in glob.glob("../models/replay/*.json"):
    for r in json.load(open(f)):
        x = r.get("fix")
        if not x or not x.get("now") or "nowPixel" not in x:
            continue
        p = None
        for base in ("../Screenshots", "../Screenshots/Training", "../Screenshots/TrainingV3"):
            c = os.path.join(base, r["file"])
            if os.path.exists(c):
                p = c
                break
        if p is None:
            continue
        img = cv2.imread(p)
        tc = np.array(r.get("truth_corners") or r["corners"], float)
        o = W.Obs({"landmarks": M.detect(img, G.board_to_image(tc)), "corners": tc.tolist(), "app_corners": r["corners"], "near": G.near_direction(G.board_to_image(tc)).tolist(), "oblique": 0, "session": 0})
        if len(o.P) < 60:
            continue
        mB = W.fit([o])[0][0]
        mC = W.fit([o], shared=(ringsC, 0.0))[0][0]
        pix = np.array(x["nowPixel"], float)[None]
        res = {"file": r["file"], "now": x["now"], "was": x["was"], "nl": len(o.P), "obl": G.obliqueness(G.board_to_image(tc))[0]}
        for name, m, rg in (("A", W.Model(tc), G.APP_RINGS), ("Alive", W.Model(r["corners"]), G.APP_RINGS), ("B", mB, G.APP_RINGS), ("C", mC, ringsC)):
            u = m.to_board(pix)[0]
            res[name] = score(u, rg)
            res["margin_" + name] = margin(u, rg)
        rows.append(res)
json.dump(rows, open("../models/wirecal/score_eval.json", "w"), indent=1)
n = len(rows)
print("verified near-tip records with images + landmarks:", n)
for k in ("Alive", "A", "B", "C"):
    ok = sum(r[k] == r["now"] for r in rows)
    print(f"  {k:<6} agrees with player's stated score: {ok}/{n}")
near = [r for r in rows if r["margin_A"] < 3.0]
print("within 3 mm of a wire under A:", len(near))
for k in ("Alive", "A", "B", "C"):
    print(f"  {k:<6} {sum(r[k] == r['now'] for r in near)}/{len(near)}")
print("disagreements A vs C:")
for r in rows:
    if r["A"] != r["C"] or r["A"] != r["B"]:
        print(f"  now={r['now']:<4} Alive={r['Alive']:<4} A={r['A']:<4} B={r['B']:<4} C={r['C']:<4} margin A={r['margin_A']:.1f} C={r['margin_C']:.1f}  {r['file']}")
