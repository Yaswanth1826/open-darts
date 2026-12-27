"""Before/after overlays: red = shipped geometry (reviewed corners + app radii), green = refined (wire-fitted corners + estimated radii). Yellow dots = detected real wire landmarks."""
import json
import sys

import cv2
import numpy as np

from . import wire_calib as W
from . import wire_geom as G

D = json.load(open("../models/wirecal/landmarks.json"))
est = json.load(open("../models/wirecal/ring_estimates.json"))
rings_c = np.median([v["rings"] for v in est.values()], axis=0)
rings_c[5] = 170.0


def draw(img, model, rings, color, scale):
    th = 1
    for R in rings:
        pts = np.array([G.polar(R, a) for a in np.linspace(0, 360, 361)])
        p = model.H @ np.c_[pts, np.ones(len(pts))].T
        p = (p[:2] / p[2]).T * scale
        cv2.polylines(img, [p.astype(np.int32)], True, color, th, cv2.LINE_AA)
    for k in range(20):
        a = 18 * k + 9
        seg = np.array([G.polar(r, a) for r in (rings[1], rings[5])])
        p = model.H @ np.c_[seg, np.ones(2)].T
        p = (p[:2] / p[2]).T * scale
        cv2.line(img, tuple(p[0].astype(int)), tuple(p[1].astype(int)), color, th, cv2.LINE_AA)


def make(rec, out):
    img = cv2.imread(rec["file"])
    o = W.Obs(rec)
    a = W.Model(o.corners0)
    c = W.fit([o], shared=(rings_c, 0.0))[0][0]
    s = 3
    big = cv2.resize(img, None, fx=s, fy=s, interpolation=cv2.INTER_CUBIC)
    for l in rec["landmarks"]:
        cv2.circle(big, (int(l["p"][0] * s), int(l["p"][1] * s)), 2, (0, 255, 255), -1)
    draw(big, a, G.APP_RINGS, (0, 0, 255), s)
    draw(big, c, rings_c, (0, 255, 0), s)
    # crop around the near-side double ring
    n = np.array(rec["near"])
    centre = a.H @ np.array([*(n * 150), 1.0])
    centre = (centre[:2] / centre[2]) * s
    x0, y0 = int(max(0, centre[0] - 360)), int(max(0, centre[1] - 270))
    crop = big[y0:y0 + 540, x0:x0 + 720]
    cv2.imwrite(out, crop)
    cv2.imwrite(out.replace(".jpg", "_full.jpg"), cv2.resize(big, None, fx=0.5, fy=0.5, interpolation=cv2.INTER_AREA), [cv2.IMWRITE_JPEG_QUALITY, 88])


by = {}
for r in D:
    if r["landmarks"]:
        by.setdefault(r["session"], []).append(r)
for sid, name in [(37, "oblique_s37"), (14, "mid"), (2, "early")]:
    if sid in by:
        make(by[sid][0], f"../models/wirecal/overlay_{name}.jpg")
        print("wrote", name, by[sid][0]["file"], "obl", round(by[sid][0]["oblique"], 2))
