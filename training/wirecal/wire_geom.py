"""Board geometry helpers for the offline wire-calibration analysis (no production code, no model).

Board plane: millimetres, x to the right, y DOWN, the bull at 0,0, the 20 at the top; angles clockwise from the 20.
"""
import math

import cv2
import numpy as np

CORNER_ANGLES = [351.0, 171.0, 261.0, 81.0]  # wires of the four calibration points, clockwise from the 20 (outer edge of the double)
SECTORS = [20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5]
# radii as the app uses them: bull, outer bull, treble in/out, double in/out
APP_RINGS = np.array([6.35, 15.9, 97.0, 105.0, 162.0, 170.0])
REG_RINGS = np.array([6.35, 15.9, 99.0, 107.0, 162.0, 170.0])
RING_NAMES = ["bull", "outer_bull", "treble_in", "treble_out", "double_in", "double_out"]
IMG_W, IMG_H = 960, 720


def polar(r, angle_deg):
    a = math.radians(angle_deg)
    return np.array([r * math.sin(a), -r * math.cos(a)])


def corner_points_mm(radius=170.0):
    return np.array([polar(radius, a) for a in CORNER_ANGLES], np.float64)


def board_to_image(corners, radius=170.0):
    """3x3 homography from board mm to photo pixels given the four photo corners."""
    src = corner_points_mm(radius)
    dst = np.asarray(corners, np.float64)
    A, b = [], []
    for (x, y), (u, v) in zip(src, dst):
        A.append([x, y, 1, 0, 0, 0, -u * x, -u * y]); b.append(u)
        A.append([0, 0, 0, x, y, 1, -v * x, -v * y]); b.append(v)
    h = np.linalg.solve(np.array(A), np.array(b))
    return np.append(h, 1.0).reshape(3, 3)


def apply(H, pts):
    pts = np.atleast_2d(np.asarray(pts, np.float64))
    q = np.c_[pts, np.ones(len(pts))] @ H.T
    return q[:, :2] / q[:, 2:3]


def jacobian(H, x, y, h=0.05):
    """2x2 Jacobian (pixels per mm) of the board-to-image map at the board point (x, y)."""
    p0 = apply(H, [[x + h, y], [x - h, y], [x, y + h], [x, y - h]])
    return np.array([(p0[0] - p0[1]) / (2 * h), (p0[2] - p0[3]) / (2 * h)]).T


def obliqueness(H):
    """(smallest / largest singular value of the Jacobian at the bull, geometric-mean px per mm there)."""
    s = np.linalg.svd(jacobian(H, 0.0, 0.0), compute_uv=False)
    return float(s[1] / s[0]), float(math.sqrt(s[0] * s[1]))


def near_direction(H):
    """Unit vector in the board plane pointing to the side of the board that is closest to the camera (the largest px per mm)."""
    xs = np.linspace(-150, 150, 7)
    rows, vals = [], []
    for x in xs:
        for y in xs:
            if x * x + y * y > 150 * 150:
                continue
            J = jacobian(H, x, y)
            rows.append([1.0, x, y])
            vals.append(math.sqrt(abs(np.linalg.det(J))))
    c = np.linalg.lstsq(np.array(rows), np.array(vals), rcond=None)[0]
    g = c[1:]
    n = np.hypot(*g)
    return g / n if n > 1e-12 else np.array([0.0, 1.0])
