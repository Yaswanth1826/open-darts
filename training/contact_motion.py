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
        self.mask = mask

    def track(self, grey):
        if self.points is None or len(self.points) < 30 or self.image.shape != grey.shape:
            return None
        return self._refine(grey)

    def _refine(self, grey):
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


class SwingReference(BoardReference):
    """Align against the last trusted board, with a second path for large movement.

    A failed track invalidates this frame. Callers must reacquire before scoring.
    The reference never moves, including after a successful track.
    """
    def __init__(self, grey, corners):
        super().__init__(grey.copy(), corners)
        self._features = None
        self.path = "lost"
        self.preview = self._thumbnail(self.image, self.corners)
        yy, xx = np.indices(self.preview.shape) - 64
        self.inside = (xx**2 + yy**2 < 48**2)

    @staticmethod
    def _thumbnail(image, corners):
        flat = to_view_matrix(corners, 128)
        return cv2.warpPerspective(image, flat, (128, 128), flags=cv2.INTER_LINEAR)

    def _check(self, image, fit):
        if fit is None:
            return False
        # Reject implausible scale, flips and rotation onto a visually similar
        # neighbouring pair of wedges. Ask the board model to reacquire instead.
        base = self.corners[1] - self.corners[0]
        axis = fit[1] - fit[0]
        scale = np.linalg.norm(axis) / max(np.linalg.norm(base), 1.)
        if not .75 <= scale <= 1.33 or axis @ base < .95 * np.linalg.norm(axis) * np.linalg.norm(base):
            return False
        poly = fit[[0, 3, 1, 2]]
        if cv2.contourArea(poly, oriented=True) * cv2.contourArea(
                self.corners[[0, 3, 1, 2]], oriented=True) <= 0:
            return False
        current = self._thumbnail(image, fit)
        diff = current.astype(np.int16) - self.preview
        # Remove a global exposure shift. A hand covering too much of the
        # board or an unrelated camera view cannot be used for a difference.
        shift = np.median(diff[self.inside])
        # Do not let centring the residual make a blocked camera look like
        # a well-aligned board under a different exposure.
        if abs(shift) > 40 or np.std(current[self.inside]) < 8:
            return False
        error = np.abs(diff - shift)
        return np.mean(error[self.inside] > 35) < .20

    def _features_at_scale(self, image, mask=None):
        small = cv2.resize(image, None, fx=.65, fy=.65, interpolation=cv2.INTER_AREA)
        region = cv2.resize(mask, small.shape[::-1]) if mask is not None else None
        return cv2.ORB_create(nfeatures=750, fastThreshold=12).detectAndCompute(small, region)

    def _coarse(self, image):
        if self._features is None:
            self._features = self._features_at_scale(self.image, self.mask)
        src, a = self._features
        dst, b = self._features_at_scale(image)
        if a is None or b is None or len(b) < 2:
            return None
        # Similar wedges can be a better descriptor match than the same wedge
        # after a large swing. Use bounded keypoint rotation, then fit only a
        # similarity transform for the initial recovery, with no free perspective.
        matches = []
        matcher = cv2.BFMatcher(cv2.NORM_HAMMING)
        for m, n in matcher.knnMatch(a, b, k=2):
            angle = src[m.queryIdx].angle - dst[m.trainIdx].angle
            if m.distance < .83 * n.distance and abs((angle + 180) % 360 - 180) < 25:
                matches.append(m)
        if len(matches) < 12:
            return None
        u = np.float32([src[m.queryIdx].pt for m in matches]) / .65
        v = np.float32([dst[m.trainIdx].pt for m in matches]) / .65
        h, ok = cv2.estimateAffinePartial2D(u, v, method=cv2.RANSAC, ransacReprojThreshold=5, maxIters=500)
        if h is None or ok.sum() < 10 or h[0, 0] < .7 or abs(h[0, 1]) > .34:
            return None
        # Undo roll before comparing optical-flow patches. A shifted starting
        # coordinate alone leaves rotated edges inside the patch.
        aligned = cv2.warpAffine(image, h, self.image.shape[::-1], flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP)
        corners = self._refine(aligned)
        return project(np.vstack([h, [0, 0, 1]]), corners) if corners is not None else None

    def track(self, grey):
        self.path = "lost"
        if self.points is None or len(self.points) < 30 or self.image.shape != grey.shape:
            return None
        fit = self._refine(grey)
        if self._check(grey, fit):
            self.path = "flow"
            return fit
        fit = self._coarse(grey)
        if self._check(grey, fit):
            self.path = "recovered"
            return fit
        return None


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
