"""Propagate a trusted board pose directly to one later frame. Offline experiment only.

Use a fixed reference to avoid accumulating consecutive flow errors. None means the
caller must run full board localization again and must not score from this estimate.
"""
import argparse
import json
from pathlib import Path
import time

import cv2
import numpy as np

from sections import nominal_corners, px_per_mm, to_view_matrix


def project(h, points):
    return cv2.perspectiveTransform(np.float32(points).reshape(1, -1, 2), h)[0]


class BoardReference:
    def __init__(self, grey, corners):
        self.image = grey
        self.corners = np.float32(corners)
        flat = to_view_matrix(self.corners, 512)
        theta = np.linspace(0, 2 * np.pi, 64, endpoint=False)
        ring = 256 + px_per_mm(512) * 167 * np.stack((np.cos(theta), np.sin(theta)), axis=1)
        polygon = project(np.linalg.inv(flat), ring)
        mask = np.zeros_like(grey)
        cv2.fillConvexPoly(mask, np.rint(polygon).astype(np.int32), 255)
        self.points = cv2.goodFeaturesToTrack(grey, 160, .018, 10, mask=mask, blockSize=5)
        self.flat = flat

    def track(self, grey):
        if self.points is None or len(self.points) < 30 or self.image.shape != grey.shape:
            return None
        a = self.points
        params = dict(winSize=(21, 21), maxLevel=3,
                      criteria=(cv2.TERM_CRITERIA_COUNT | cv2.TERM_CRITERIA_EPS, 20, .03))
        b, ok, error = cv2.calcOpticalFlowPyrLK(self.image, grey, a, None, **params)
        back, reverse, _ = cv2.calcOpticalFlowPyrLK(grey, self.image, b, None, **params)
        valid = ((ok & reverse).ravel() > 0) & (error.ravel() < 22)
        valid &= np.linalg.norm((a - back).reshape(-1, 2), axis=1) < 1.0
        if valid.sum() < max(24, .45 * len(a)):
            return None
        h, inliers = cv2.findHomography(a[valid], b[valid], cv2.RANSAC, 1.5, maxIters=300)
        if h is None or inliers.mean() < .80:
            return None
        # A patch of a hand or one wedge cannot establish the pose of the entire board.
        p = project(self.flat, a[valid][inliers.ravel() > 0]) - 256
        quadrants = (p[:, 0] > 0).astype(int) + 2 * (p[:, 1] > 0)
        if np.bincount(quadrants, minlength=4).min() < 3:
            return None
        fit = project(h, self.corners)
        if not np.isfinite(fit).all() or not cv2.isContourConvex(fit[[0, 3, 1, 2]]):
            return None
        return fit


def benchmark(root, manifest):
    # Labels for the second frame are used only to measure error after tracking.
    rows = json.loads(manifest.read_text())
    for swing in (False, True):
        errors, costs = [], []
        for before, after, *_ in rows:
            def read(name):
                stem = Path(name).name.removesuffix("_flat0.jpg")
                data = json.loads((root / (stem + ".labels.json")).read_text())
                return cv2.imread(str(root / (stem + ".jpg")), 0), data["corners"]

            a, initial = read(before)
            b, truth = read(after)
            if swing:
                height, width = b.shape
                m = cv2.getRotationMatrix2D((width / 2, height / 2), 3, .98)
                m[0, 2] += width * .045
                b = cv2.warpAffine(b, m, (width, height))
                truth = project(np.vstack((m, [0, 0, 1])), truth)
            ref = BoardReference(a, initial)
            start = time.perf_counter()
            estimate = ref.track(b)
            costs.append(1000 * (time.perf_counter() - start))
            if estimate is None:
                continue
            corners = project(to_view_matrix(truth, 512), estimate)
            errors.append(np.linalg.norm(corners - nominal_corners(512), axis=1).max() / px_per_mm(512))
        print("extra swing", swing, "accepted", len(errors), "/", len(rows),
              "max corner error mm p50/p90", np.percentile(errors, [50, 90]) if errors else None,
              "above 3 mm", sum(x > 3 for x in errors),
              "tracking ms p50/p90", np.percentile(costs, [50, 90]), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--root", type=Path, default=Path("Screenshots/Holdout"))
    cv2.setNumThreads(1)
    args = parser.parse_args()
    benchmark(args.root, args.manifest)
