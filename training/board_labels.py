"""BoardNet labels: teach a network to read the board itself, without a calibration step.

Every reviewed photo has four corner clicks (cal1..cal4, wires at CORNER_ANGLES on the 170 mm outer double edge). Those
four points give the photo -> board-millimetre homography, so EVERY pixel of the photo gets a free, exact label:
where on the canonical board it is (x, y in mm, the bull at 0, 0, the 20 at the top). A network trained on that learns the
board the way a person does: it sees wires, rings and numbers and works out where each pixel sits, so a moved camera or a
new angle needs no clicks. Darts, hands and shadows over the board keep their label (the board under them is known).

Targets for one sample (input size S, output stride STRIDE, output grid G = S / STRIDE):
    mm      [2, G, G]  float32  board position of every cell in units of MM_SCALE mm (x right, y down)
    valid   [G, G]     bool     cell shows the board (radius <= VALID_MM and not behind the camera horizon)
    cls     [G, G]     int64    section class as in sections.py (0 = off board ... 82), -1 where not valid
    heat    [5, G, G]  float32  gaussian peaks on: bull centre, then the wire crossings of the 4 ring edges
                                (treble inner, treble outer, double inner, double outer) of all 20 wires
No mirror flips are used anywhere: a mirrored board has its numbers in the wrong order.

This module only creates samples; nothing in it replaces the YOLOX or SectionNet code.
"""
import math

import cv2
import numpy as np

import sections

STRIDE = 4
MM_SCALE = 100.0
VALID_MM = 200.0  # a little outside the 170 mm double edge so the net also learns where the board ends
RING_EDGES_MM = (sections.TREBLE_MM[0], sections.TREBLE_MM[1], sections.DOUBLE_MM, sections.BOARD_MM)
HEAT_SIGMA_PX = 1.6  # in output cells


def corner_points_mm():
    """Board millimetres (x right, y down) of cal1..cal4."""
    return np.array([[sections.BOARD_MM * math.sin(math.radians(a)), -sections.BOARD_MM * math.cos(math.radians(a))]
                     for a in sections.CORNER_ANGLES], dtype=np.float64)


def photo_to_mm_matrix(corners):
    return cv2.getPerspectiveTransform(np.float32(corners), corner_points_mm().astype(np.float32)).astype(np.float64)


def wire_crossings_mm():
    """[4, 20, 2] board positions where each ring edge meets each of the 20 wires."""
    out = np.zeros((4, 20, 2))
    for k in range(20):
        a = math.radians(9 + 18 * k)  # the wire between sector k and k + 1 (clockwise from the 20)
        for e, r in enumerate(RING_EDGES_MM):
            out[e, k] = (r * math.sin(a), -r * math.cos(a))
    return out


def apply(h, pts):
    """Homography h on Nx2 points; returns (points, w) so callers can reject points behind the horizon."""
    pts = np.asarray(pts, np.float64).reshape(-1, 2)
    p = np.c_[pts, np.ones(len(pts))] @ h.T
    w = p[:, 2]
    safe = np.where(np.abs(w) < 1e-9, 1e-9, w)
    return p[:, :2] / safe[:, None], w


def letterbox_matrix(width, height, size):
    """Photo pixels -> square input pixels, keeping the aspect ratio and centring (grey borders)."""
    s = size / max(width, height)
    return np.array([[s, 0, (size - width * s) / 2], [0, s, (size - height * s) / 2], [0, 0, 1]], np.float64)


def random_pose(rng, size, strength=1.0):
    """A random camera change on the square input: in-plane turn, zoom, shift and a little perspective (no mirroring)."""
    angle = math.radians(rng.uniform(-25, 25) * strength)
    zoom = math.exp(rng.uniform(-0.25, 0.2) * strength)
    shift = rng.uniform(-0.12, 0.12, 2) * size * strength
    c, s = math.cos(angle) * zoom, math.sin(angle) * zoom
    cx = size / 2
    a = np.array([[c, -s, cx - c * cx + s * cx + shift[0]], [s, c, cx - s * cx - c * cx + shift[1]], [0, 0, 1]], np.float64)
    tilt = np.eye(3)
    tilt[2, :2] = rng.uniform(-0.0006, 0.0006, 2) * strength  # keystone, per pixel at size 512
    t = np.array([[1, 0, -cx], [0, 1, -cx], [0, 0, 1]], np.float64)
    return a @ np.linalg.inv(t) @ tilt @ t


def photometric(img, rng, strength=1.0):
    """Brightness, contrast, saturation, colour cast and blur: boards come in other colours and lights."""
    x = img.astype(np.float32)
    x = x * (1 + rng.uniform(-0.3, 0.3) * strength) + rng.uniform(-25, 25) * strength
    x = x * (1 + rng.uniform(-0.12, 0.12, 3) * strength)
    grey = x.mean(axis=2, keepdims=True)
    x = grey + (x - grey) * (1 + rng.uniform(-0.5, 0.5) * strength)
    if rng.random() < 0.3 * strength:
        k = int(rng.choice([3, 5]))
        x = cv2.GaussianBlur(x, (k, k), 0)
    if rng.random() < 0.3 * strength:
        x = x + rng.normal(0, 4 * strength, x.shape)
    return np.clip(x, 0, 255).astype(np.uint8)


def make_sample(photo, corners, size=512, rng=None, strength=1.0, occlude=0.0):
    """(image [size, size, 3] uint8, targets dict) for a photo and its true four corners.

    With rng=None there is no augmentation (plain letterbox); with an rng the camera and the colours are changed."""
    h, w = photo.shape[:2]
    a = letterbox_matrix(w, h, size)
    if rng is not None:
        a = random_pose(rng, size, strength) @ a
    image = cv2.warpPerspective(photo, a, (size, size), flags=cv2.INTER_LINEAR, borderValue=(114, 114, 114))
    if rng is not None:
        image = photometric(image, rng, strength)
    to_mm = photo_to_mm_matrix(corners) @ np.linalg.inv(a)  # input pixels -> board mm
    if rng is not None and occlude > 0 and rng.random() < occlude:
        import board_occlude
        image = board_occlude.occlude(image, np.linalg.inv(to_mm), rng)
    return image, targets_for(to_mm, size)


def targets_for(to_mm, size):
    g = size // STRIDE
    ys, xs = np.mgrid[0:g, 0:g]
    cells = np.stack([(xs + 0.5) * STRIDE, (ys + 0.5) * STRIDE], -1).reshape(-1, 2)
    mm, w = apply(to_mm, cells)
    from_mm = np.linalg.inv(to_mm)
    bull_px, bull_w = apply(from_mm, [[0.0, 0.0]])
    side = np.sign(apply(to_mm, bull_px)[1][0]) or 1.0  # the bull is in front of the camera; cells with the other sign are beyond the horizon
    mm_side = np.sign(bull_w[0]) or 1.0
    ahead = w * side > 0
    r = np.hypot(mm[:, 0], mm[:, 1])
    valid = ahead & (r <= VALID_MM)
    mm = np.where(valid[:, None], mm, 0.0)
    cls = np.where(valid, sections.class_of_mm(mm[:, 0], mm[:, 1]), -1)

    heat = np.zeros((5, g, g), np.float32)
    points = [np.zeros((1, 2))] + [wire_crossings_mm()[e] for e in range(4)]
    for channel, pts in enumerate(points):
        px, pw = apply(from_mm, pts)
        for (x, y), ok in zip(px / STRIDE, pw * mm_side > 0):
            if ok and -3 < x < g + 3 and -3 < y < g + 3:
                stamp(heat[channel], x, y)
    return {
        "mm": (mm / MM_SCALE).T.reshape(2, g, g).astype(np.float32),
        "valid": valid.reshape(g, g),
        "cls": cls.reshape(g, g).astype(np.int64),
        "heat": heat,
    }


def stamp(channel, x, y):
    """Gaussian peak (value 1 at the centre of cell floor(x), floor(y) when x, y fall on a cell centre) into one heat channel."""
    g = channel.shape[0]
    r = int(HEAT_SIGMA_PX * 3) + 1
    x0, y0 = int(math.floor(x)), int(math.floor(y))
    for yy in range(max(0, y0 - r), min(g, y0 + r + 1)):
        for xx in range(max(0, x0 - r), min(g, x0 + r + 1)):
            v = math.exp(-(((xx + 0.5 - x) ** 2 + (yy + 0.5 - y) ** 2) / (2 * HEAT_SIGMA_PX ** 2)))
            if v > channel[yy, xx]:
                channel[yy, xx] = v


def selftest():
    corners = np.float32([[300, 100], [500, 650], [200, 400], [700, 250]])
    # the corners must map to their own board points, and the bull to the cell where heat channel 0 peaks
    m = photo_to_mm_matrix(corners)
    back, _ = apply(m, corners)
    assert np.allclose(back, corner_points_mm(), atol=1e-3), back
    photo = np.zeros((720, 960, 3), np.uint8)
    image, t = make_sample(photo, corners, 512)
    assert image.shape == (512, 512, 3) and t["mm"].shape == (2, 128, 128) and t["heat"].shape == (5, 128, 128)
    to_mm = m @ np.linalg.inv(letterbox_matrix(960, 720, 512))
    bull, _ = apply(np.linalg.inv(to_mm), [[0, 0]])
    cx, cy = (bull[0] / STRIDE).astype(int)
    assert t["heat"][0, cy - 1:cy + 2, cx - 1:cx + 2].max() > 0.7
    assert t["cls"][cy, cx] in (1, 2)
    rng = np.random.default_rng(0)
    for _ in range(20):
        _, t = make_sample(photo, corners, 512, rng)
        assert t["valid"].any() and np.isfinite(t["mm"]).all()
    print("board_labels selftest ok")


if __name__ == "__main__":
    selftest()
