"""Synthetic depth stress test on registered greyscale pairs.

Slide the changed foreground toward the contact along the measured shaft, stopping
at the original point. This tests the opposite assumption to deleting pixels near
the board. Background bleed, old darts, shadows and weak axis estimates all limit
the approximation. Never use these examples as labels for real short-point accuracy.
"""
import cv2
import numpy as np


def insert_deeper(pair, point, direction, distance, grey=None):
    """Output one synthetic current frame. The reference and contact stay fixed."""
    if distance <= 0 or np.linalg.norm(direction) < .9:
        return pair[1].copy()
    a, b = pair
    h, w = a.shape[:2]
    if a.ndim == 3 and grey is None:
        raise ValueError("RGB insertion needs matching greyscale views for the same foreground mask")
    x, y = point
    dx, dy = direction
    # Limit foreground extraction to the shaft corridor. Outside the corridor
    # preserve the actual current image, including other darts in the scene.
    yy, xx = np.ogrid[:h, :w]
    along = (xx - x)*dx + (yy - y)*dy
    across = np.abs((yy - y)*dx - (xx - x)*dy)
    diff = cv2.absdiff(*(grey if grey is not None else pair))
    alpha = cv2.blur(diff, (5, 5)).astype(np.float32)
    alpha = np.clip((alpha - 10) / 24, 0, 1)
    alpha *= np.clip((along + 3) / 3, 0, 1)
    alpha *= np.clip((10 + .14 * along - across) / 4, 0, 1)
    shift = np.float32([[1, 0, -distance*dx], [0, 1, -distance*dy]])
    metal = cv2.warpAffine(b, shift, (w, h))
    moved = cv2.warpAffine(alpha, shift, (w, h))
    moved *= np.clip(along + .5, 0, 1)
    if a.ndim == 3:
        alpha, moved = alpha[..., None], moved[..., None]
    base = b + (a.astype(np.float32) - b) * alpha
    return np.clip(base * (1 - moved) + moved * metal, 0, 255).astype(np.uint8)
