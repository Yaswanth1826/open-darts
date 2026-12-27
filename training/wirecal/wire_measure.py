"""Finds the real wires of the dartboard in a photo (offline analysis, no model, no production code).

For every ring (bull, outer bull, treble in/out, double in/out) and every sector wire the colour profile of the photo is sampled
along a line through the predicted position (from the reviewed corners) and the position of the strongest colour edge is
taken as the physical boundary. A landmark is a point in the photo, independent of any later fit:

    ring landmark:  pixel p on ring i                 (constraint |board(p)| = R_i)
    wire landmark:  pixel p on the wire at angle a_k  (constraint board(p) lies on the ray at a_k)
"""
import math

import cv2
import numpy as np

from . import wire_geom as G

STEP_MM = 0.2
SIGMA_MM = 0.45
MIN_CONTRAST = 45.0   # colour distance (RGB, 0-255) between the two sides of the edge
MIN_PEAK_RATIO = 1.6  # main edge against the strongest other edge in the window

RING_WINDOW = [2.5, 3.0, 5.0, 5.0, 4.0, 4.0]  # half window (mm) around each nominal ring radius
RING_ANGLE_OFFSETS = (-5.0, 0.0, 5.0)           # degrees from the middle of a sector
WIRE_RADII = [25.0, 45.0, 70.0, 88.0, 101.0, 120.0, 140.0, 154.0, 166.0]
WIRE_WINDOW_MM = 4.5


def _smooth(profiles, sigma_samples):
    k = int(math.ceil(sigma_samples * 3))
    x = np.arange(-k, k + 1)
    w = np.exp(-0.5 * (x / sigma_samples) ** 2)
    w /= w.sum()
    out = np.empty_like(profiles)
    for c in range(profiles.shape[-1]):
        padded = np.pad(profiles[..., c], ((0, 0), (k, k)), mode="edge")
        out[..., c] = np.apply_along_axis(lambda v: np.convolve(v, w, mode="valid"), 1, padded)
    return out


def _sample(img, H, pts):
    p = G.apply(H, pts.reshape(-1, 2)).reshape(pts.shape)
    mapx = p[..., 0].astype(np.float32)
    mapy = p[..., 1].astype(np.float32)
    col = cv2.remap(img, mapx, mapy, cv2.INTER_LINEAR, borderMode=cv2.BORDER_CONSTANT, borderValue=(-1, -1, -1))
    inside = (p[..., 0] >= 1) & (p[..., 0] <= img.shape[1] - 2) & (p[..., 1] >= 1) & (p[..., 1] <= img.shape[0] - 2)
    return col, p, inside


def _edges(col, inside, step_mm):
    """Per profile: (index of the strongest edge (sub-sample), contrast, peak ratio) or None when it is unusable."""
    n = col.shape[0]
    sm = _smooth(col, SIGMA_MM / step_mm)
    g = np.linalg.norm(np.gradient(sm, axis=1), axis=2) / step_mm
    res = []
    guard = int(round(1.5 / step_mm))
    side = int(round(2.5 / step_mm))
    for i in range(n):
        if not inside[i].all():
            res.append(None)
            continue
        gi = g[i]
        j = int(np.argmax(gi[2:-2])) + 2
        if j - side < 0 or j + side >= gi.size:
            res.append(None)
            continue
        other = np.concatenate([gi[:max(0, j - guard)], gi[j + guard + 1:]])
        ratio = gi[j] / (other.max() + 1e-6) if other.size else 99.0
        a = sm[i, j - side:j - guard // 2 + 1].mean(axis=0)
        b = sm[i, j + guard // 2:j + side + 1].mean(axis=0)
        contrast = float(np.linalg.norm(a - b))
        if contrast < MIN_CONTRAST or ratio < MIN_PEAK_RATIO:
            res.append(None)
            continue
        d1, d2, d3 = gi[j - 1], gi[j], gi[j + 1]
        denom = d1 - 2 * d2 + d3
        off = 0.5 * (d1 - d3) / denom if abs(denom) > 1e-9 else 0.0
        res.append((j + float(np.clip(off, -0.5, 0.5)), contrast, float(ratio)))
    return res


def detect(img, H0, rings=G.APP_RINGS):
    """All landmarks found in [img] (BGR uint8) around the prediction of [H0]; a list of dicts."""
    img = img.astype(np.float32)[..., ::-1].copy()  # RGB
    out = []
    # ring landmarks
    for ri, R in enumerate(rings):
        W = RING_WINDOW[ri]
        t = np.arange(-W, W + 1e-9, STEP_MM)
        angles = [18.0 * k + o for k in range(20) for o in RING_ANGLE_OFFSETS]
        pts = np.array([[G.polar(R + tt, a) for tt in t] for a in angles])
        col, pix, inside = _sample(img, H0, pts)
        for idx, e in enumerate(_edges(col, inside, STEP_MM)):
            if e is None:
                continue
            j, contrast, ratio = e
            r_meas = R + t[0] + j * STEP_MM
            a = angles[idx]
            u = G.polar(r_meas, a)
            out.append({"kind": "ring", "ring": ri, "sector": idx // len(RING_ANGLE_OFFSETS), "angle": a, "nominal": float(R),
                        "measured": float(r_meas), "u0": u.tolist(), "p": G.apply(H0, u)[0].tolist(), "contrast": contrast, "ratio": ratio})
    # wire landmarks
    for k in range(20):
        a_w = 9.0 + 18.0 * k
        for r in WIRE_RADII:
            half_deg = math.degrees(WIRE_WINDOW_MM / r)
            d = np.arange(-half_deg, half_deg + 1e-9, math.degrees(STEP_MM / r))
            pts = np.array([[G.polar(r, a_w + dd) for dd in d]])
            col, pix, inside = _sample(img, H0, pts)
            e = _edges(col, inside, STEP_MM)[0]
            if e is None:
                continue
            j, contrast, ratio = e
            a_meas = a_w + d[0] + j * (d[1] - d[0])
            u = G.polar(r, a_meas)
            out.append({"kind": "wire", "wire": k, "sector": k, "angle": a_w, "radius": float(r), "nominal": a_w, "measured": float(a_meas),
                        "u0": u.tolist(), "p": G.apply(H0, u)[0].tolist(), "contrast": contrast, "ratio": ratio})
    return out
