"""Board sections as image labels: the geometry shared by the dataset builder, the trainer and the evaluation.

A flat view is the board seen square-on, drawn the way the app's WarpMap does it: the bull in the middle and the 170 mm
outer double edge at FLAT_SCALE of the view width (so a view made here matches what the app can produce).

Every pixel of a view belongs to one of NUM_CLASSES sections:
    0            off the board
    1, 2         double bull, single bull
    3 .. 82      3 + 4 * sector + ring, sector 0 = the 20 at the top then clockwise, ring 0 = inner single,
                 1 = treble, 2 = outer single, 3 = double

The input of a training sample is the photo flattened with *estimated* corners (which may be a few mm off, as in the app)
while the label is read through the *true* corners. A model trained on that has to read the wires and numbers in the
picture instead of trusting the geometry.
"""
import math

import cv2
import numpy as np

FLAT_SCALE = 0.37628
BOARD_MM = 170.0
SECTORS = [20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5]
CORNER_ANGLES = [351.0, 171.0, 261.0, 81.0]  # wires of cal1..cal4, degrees clockwise from the 20
DB_MM, SB_MM = 6.35, 15.9
TREBLE_MM = (97.0, 105.0)  # as the app sees it, about 2 mm inside the regulation 99-107
DOUBLE_MM = 162.0
NUM_CLASSES = 3 + 20 * 4
RING_LETTER = ["S", "T", "S", "D"]
PAD = 114


def px_per_mm(size):
    return size * FLAT_SCALE / BOARD_MM


def nominal_corners(size):
    r = px_per_mm(size) * BOARD_MM
    return np.array([[size / 2 + r * math.sin(math.radians(a)), size / 2 - r * math.cos(math.radians(a))]
                     for a in CORNER_ANGLES], dtype=np.float32)


def to_view_matrix(corners, size):
    """3x3 matrix taking photo pixels to view pixels when the board corners are at `corners`."""
    return cv2.getPerspectiveTransform(np.float32(corners), nominal_corners(size))


def view_to_mm(points, size):
    """View pixels to board millimetres (x right, y down, the bull at 0, 0), assuming the view is exact."""
    return (np.asarray(points, np.float64) - size / 2) / px_per_mm(size)


def class_of_mm(x, y):
    """Section class of board positions (arrays or scalars, millimetres)."""
    x, y = np.asarray(x, np.float64), np.asarray(y, np.float64)
    r = np.hypot(x, y)
    sector = (((np.degrees(np.arctan2(x, -y)) + 9) % 360) // 18).astype(np.int64)
    ring = np.select([r <= TREBLE_MM[0], r <= TREBLE_MM[1], r <= DOUBLE_MM], [0, 1, 2], default=3)
    cls = 3 + sector * 4 + ring
    cls = np.where(r <= BOARD_MM, cls, 0)
    cls = np.where(r <= SB_MM, 2, cls)
    return np.where(r <= DB_MM, 1, cls)


def name_of(cls):
    """'T20', 'D6', 'S5', 'SB', 'DB' or 'miss' for a class."""
    if cls == 0:
        return "miss"
    if cls == 1:
        return "DB"
    if cls == 2:
        return "SB"
    sector, ring = divmod(cls - 3, 4)
    return "%s%d" % (RING_LETTER[ring], SECTORS[sector])


def score_of(x, y):
    return name_of(int(class_of_mm(x, y)))


def wire_distance_mm(x, y):
    """How far (mm) the position is from the nearest wire or ring edge: the room geometry has before a small corner error flips the score."""
    r = float(np.hypot(x, y))
    rings = min(abs(r - edge) for edge in (DB_MM, SB_MM, TREBLE_MM[0], TREBLE_MM[1], DOUBLE_MM, BOARD_MM))
    if r <= SB_MM:
        return rings
    offset = (math.degrees(math.atan2(x, -y)) + 9) % 18  # degrees from the previous wire
    wire = r * math.sin(math.radians(min(offset, 18 - offset)))
    return min(rings, wire)


def hybrid_score(geometry, read, wire_mm, margin_mm):
    """The geometric score unless the tip is within margin_mm of a wire; there the score read from the picture decides."""
    return read if wire_mm < margin_mm else geometry


def flatten(photo, est_corners, size):
    """The photo drawn square-on with the board at `est_corners`; returns (view, photo->view matrix)."""
    h = to_view_matrix(est_corners, size)
    return cv2.warpPerspective(photo, h, (size, size), flags=cv2.INTER_LINEAR, borderValue=(PAD, PAD, PAD)), h


def section_map(est_corners, true_corners, size, out=None):
    """Class of every pixel of the view made with est_corners, according to the board at true_corners.

    The result is out x out (default size x size, int64); a smaller `out` samples the view at the centres of coarser cells."""
    out = out or size
    to_true = to_view_matrix(true_corners, size) @ np.linalg.inv(to_view_matrix(est_corners, size))
    u, v = np.meshgrid((np.arange(out) + 0.5) * size / out, (np.arange(out) + 0.5) * size / out)
    grid = np.stack([u, v], -1).reshape(-1, 1, 2).astype(np.float64)
    nominal = cv2.perspectiveTransform(grid, to_true).reshape(out, out, 2)
    mm = view_to_mm(nominal, size)
    return class_of_mm(mm[..., 0], mm[..., 1])


def to_view(points, h):
    if not len(points):
        return np.zeros((0, 2))
    return cv2.perspectiveTransform(np.float64(points)[None], h)[0]


def to_mm(points, corners, size):
    """Photo pixels to board millimetres through the board at `corners`."""
    return view_to_mm(to_view(points, to_view_matrix(corners, size)), size)


def heatmap(points, size, sigma_mm=3.0):
    """Gaussian bumps (peak 1) at view pixels `points`."""
    out = np.zeros((size, size), np.float32)
    s = sigma_mm * px_per_mm(size)
    ys, xs = np.mgrid[0:size, 0:size]
    for x, y in points:
        out = np.maximum(out, np.exp(-(((xs + 0.5 - x) ** 2 + (ys + 0.5 - y) ** 2) / (2 * s * s))).astype(np.float32))
    return out


def selftest():
    for angle, ring_r, want in [(0, 50, "S20"), (0, 101, "T20"), (0, 166, "D20"), (18, 50, "S1"), (90, 130, "S6"),
                                (90, 101, "T6"), (180, 166, "D3"), (270, 50, "S11"), (0, 10, "SB"), (0, 3, "DB"), (0, 175, "miss")]:
        x, y = ring_r * math.sin(math.radians(angle)), -ring_r * math.cos(math.radians(angle))
        assert score_of(x, y) == want, (angle, ring_r, score_of(x, y), want)
    size = 384
    exact = section_map(nominal_corners(size), nominal_corners(size), size)
    assert name_of(int(exact[size // 2, size // 2])) in ("DB", "SB")
    assert name_of(int(exact[int(size * 0.2), size // 2])) in ("S20", "T20", "D20"), name_of(int(exact[int(size * 0.2), size // 2]))
    assert set(np.unique(exact)) <= set(range(NUM_CLASSES))
    shifted = nominal_corners(size) + np.float32([3, 0])  # board 3 px right of where the view thinks it is
    moved = section_map(nominal_corners(size), shifted, size)
    assert (moved != exact).mean() > 0.001
    print("sections selftest ok")


if __name__ == "__main__":
    selftest()
