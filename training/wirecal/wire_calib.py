"""Step 2 of the wire-calibration analysis: compare calibration models on the measured wire landmarks (offline, no production code).

Models (all map photo pixels to board millimetres and are scored on landmarks that were NOT used to fit them):
    A      four reviewed corners, app ring radii                      (the shipped geometry, with the best possible corners)
    A_live the four corners the app found itself, app ring radii        (what the live game used)
    B      homography refitted on many wire landmarks, app ring radii
    C1     B + ring radii estimated per session
    C2     C1 + one-parameter lens distortion estimated per session
Residuals: ring landmark = |u| - R ; wire landmark = distance of u from the wire line ; both in mm and (times the local scale) in px.
"""
import math

import cv2
import numpy as np
from scipy.optimize import least_squares

from . import wire_geom as G

C0 = np.array([480.0, 360.0])
F0 = 700.0


class Obs:
    """The landmarks of one photo as arrays."""

    def __init__(self, rec, sel=None):
        lm = rec["landmarks"]
        self.rec = rec
        self.corners0 = np.array(rec["corners"], float)
        self.app = np.array(rec["app_corners"], float) if rec.get("app_corners") else None
        self.P = np.array([l["p"] for l in lm], float).reshape(-1, 2)
        self.kind = np.array([0 if l["kind"] == "ring" else 1 for l in lm], int)
        self.ring = np.array([l.get("ring", -1) for l in lm], int)
        self.ang = np.array([l["angle"] for l in lm], float)
        self.sector = np.array([l["sector"] for l in lm], int)
        self.u0 = np.array([l["u0"] for l in lm], float).reshape(-1, 2)
        near = np.array(rec["near"], float)
        self.depth = self.u0 @ near / 170.0
        r0 = np.hypot(self.u0[:, 0], self.u0[:, 1])
        self.side = np.where(r0 < 25, 1, np.where(self.depth > 0.33, 2, np.where(self.depth < -0.33, 0, 1)))  # 0 far, 1 side/centre, 2 near
        self.H0 = G.board_to_image(self.corners0)
        # local px per mm along the direction the residual is measured in
        d = np.where(self.kind[:, None] == 0, self.u0 / np.maximum(r0, 1e-6)[:, None], np.c_[np.cos(np.radians(self.ang)), np.sin(np.radians(self.ang))])
        self.scale = np.array([np.linalg.norm(G.jacobian(self.H0, *self.u0[i]) @ d[i]) for i in range(len(self.P))])
        self.mask = np.ones(len(self.P), bool) if sel is None else sel

    def subset(self, mask):
        o = object.__new__(Obs)
        o.__dict__.update(self.__dict__)
        o.mask = mask
        return o


def undistort(P, k):
    if k == 0.0:
        return P
    q = (P - C0)
    rho2 = (q ** 2).sum(1, keepdims=True) / F0 ** 2
    return C0 + q / (1.0 + k * rho2)


class Model:
    def __init__(self, corners, rings=G.APP_RINGS, k=0.0):
        self.corners = np.asarray(corners, float)
        self.rings = np.asarray(rings, float)
        self.k = float(k)
        self.H = G.board_to_image(self.corners)
        self.Hinv = np.linalg.inv(self.H)

    def to_board(self, P):
        return G.apply(self.Hinv, undistort(P, self.k))

    def residual_mm(self, o: Obs):
        u = self.to_board(o.P)
        r = np.hypot(u[:, 0], u[:, 1])
        ring_e = r - self.rings[np.maximum(o.ring, 0)]
        n = np.c_[np.cos(np.radians(o.ang)), np.sin(np.radians(o.ang))]
        wire_e = (u * n).sum(1)
        return np.where(o.kind == 0, ring_e, wire_e)

    def residual_px(self, o: Obs):
        return self.residual_mm(o) * o.scale


def fit(obs_list, rings0=G.APP_RINGS, free_rings=False, free_k=False, shared=None, f_scale=0.7):
    """Fit the corner positions of every photo (8 numbers each) and, shared by the photos, optional ring radii (all but the outer double) and k.

    [shared] = (rings, k) to keep radii/k fixed at values estimated elsewhere (then free_rings/free_k are ignored).
    Returns (models, rings, k)."""
    n = len(obs_list)
    if shared is not None:
        rings0, k0 = shared
        free_rings = free_k = False
    else:
        k0 = 0.0
    x0 = np.concatenate([np.zeros(8 * n), np.zeros(5 if free_rings else 0), np.zeros(1 if free_k else 0)])

    def unpack(x):
        d = x[:8 * n].reshape(n, 4, 2)
        i = 8 * n
        rings = np.array(rings0, float)
        if free_rings:
            rings[:5] += x[i:i + 5]
            i += 5
        k = k0 + (x[i] if free_k else 0.0)
        return d, rings, k

    def fun(x):
        d, rings, k = unpack(x)
        out = []
        for j, o in enumerate(obs_list):
            m = Model(o.corners0 + d[j], rings, k)
            out.append(m.residual_px(o)[o.mask])
        reg = [x[:8 * n] / 30.0]  # very weak: keeps corners of photos with few landmarks from running away
        if free_rings:
            reg.append(x[8 * n:8 * n + 5] / 8.0)
        if free_k:
            reg.append(x[-1:] / 0.5)
        return np.concatenate(out + reg)

    res = least_squares(fun, x0, loss="soft_l1", f_scale=f_scale, x_scale=1.0, max_nfev=60)
    d, rings, k = unpack(res.x)
    return [Model(o.corners0 + d[j], rings, k) for j, o in enumerate(obs_list)], rings, k
