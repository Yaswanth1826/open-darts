"""Synthetic hands and darts painted over a training frame (the board labels stay as they are: the network must still know
where every part of the board is when a hand or darts cover it).

Real play is mostly like this: a hand reaching in to pull darts or to turn a tip so it shows, two or three darts in one spot,
one dart hidden behind another. occlude() draws, at random, any of:
    hands    pinch (thumb + index meeting on a dart), point, flat, fist; skin tones from pale to dark, sometimes a sleeve
    darts    one to four darts, as singles, as a tight cluster (tips within a few mm, different angles) or as a dart directly
             behind another (same axis, the flight of the front one covers the one behind)
    mixed    a hand that pulls a dart out of a cluster (fingertips on the tip, the dart drawn under the fingers)
Sizes follow the board's pixel size, so they scale with zoom and camera distance.

    from board_occlude import occlude
    image = occlude(image, from_mm, rng)     # from_mm: homography board mm -> image pixels
"""
import cv2
import numpy as np

SKIN = [(236, 198, 176), (224, 172, 140), (205, 150, 110), (176, 120, 84), (141, 92, 62), (104, 66, 44), (78, 50, 36)]
BARREL = [(190, 190, 195), (200, 200, 205), (205, 170, 70), (60, 60, 64), (95, 95, 100), (215, 215, 220), (180, 60, 50), (50, 90, 170)]
FLIGHT = [(20, 20, 20), (235, 235, 235), (200, 40, 40), (40, 80, 200), (230, 190, 30), (40, 150, 60), (220, 90, 160), (110, 50, 160), (240, 120, 30)]
CLOTH = [(40, 40, 50), (90, 90, 100), (170, 60, 50), (50, 80, 150), (210, 210, 210), (60, 110, 70)]


def _px_per_mm(from_mm):
    pts = np.float64([[0, 0], [170, 0], [0, 170], [-170, 0], [0, -170]])
    q = np.c_[pts, np.ones(5)] @ from_mm.T
    q = q[:, :2] / q[:, 2:3]
    return float(np.mean(np.hypot(*(q[1:] - q[0]).T)) / 170), q[0]


def _to_px(from_mm, x, y):
    q = from_mm @ np.float64([x, y, 1.0])
    return q[:2] / q[2]


def _paint(img, mask, color, rng, shade=0.3, soft=0.9, alpha=1.0, texture=0.03):
    x, y, w, h = cv2.boundingRect(mask)
    if w == 0 or h == 0:
        return
    x0, y0, x1, y1 = max(x - 4, 0), max(y - 4, 0), min(x + w + 4, img.shape[1]), min(y + h + 4, img.shape[0])
    m = mask[y0:y1, x0:x1]
    soft_m = cv2.GaussianBlur(m, (0, 0), soft).astype(np.float32) / 255 * alpha
    d = cv2.distanceTransform((m > 127).astype(np.uint8), cv2.DIST_L2, 3)
    d = d / max(float(d.max()), 1.0)
    col = np.float32(color)[::-1][None, None, :] * (1 - shade * (1 - d)[..., None])  # palettes are RGB, image is BGR
    if texture:
        col = col * (1 + texture * rng.standard_normal(col.shape[:2])[..., None].astype(np.float32))
    roi = img[y0:y1, x0:x1].astype(np.float32)
    img[y0:y1, x0:x1] = np.clip(roi * (1 - soft_m[..., None]) + col * soft_m[..., None], 0, 255).astype(np.uint8)


def _canvas(img):
    return np.zeros(img.shape[:2], np.uint8)


def _capsule(mask, a, b, wa, wb=None):
    wb = wa if wb is None else wb
    a, b = np.float64(a), np.float64(b)
    n = np.array([-(b - a)[1], (b - a)[0]])
    n = n / (np.linalg.norm(n) + 1e-9)
    poly = np.int32([a + n * wa / 2, b + n * wb / 2, b - n * wb / 2, a - n * wa / 2])
    cv2.fillConvexPoly(mask, poly, 255, cv2.LINE_AA)
    cv2.circle(mask, tuple(int(v) for v in a), max(int(wa / 2), 1), 255, -1, cv2.LINE_AA)
    cv2.circle(mask, tuple(int(v) for v in b), max(int(wb / 2), 1), 255, -1, cv2.LINE_AA)


def _shadow(img, mask, off, alpha, rng):
    sh = cv2.warpAffine(mask, np.float32([[1, 0, off[0]], [0, 1, off[1]]]), (mask.shape[1], mask.shape[0]))
    sh = cv2.GaussianBlur(sh, (0, 0), 3)
    _paint(img, sh, (0, 0, 0), rng, shade=0, soft=1, alpha=alpha, texture=0)


def draw_dart(img, tip, ang, ppm, rng, bias=None):
    """A dart seen from the side: tip at `tip` (px), the flight along direction ang (radians) away from the tip."""
    d = np.array([np.cos(ang), np.sin(ang)])
    n = np.array([-d[1], d[0]])
    tip = np.float64(tip)
    steel = rng.uniform(3, 9) * ppm
    barrel_len = rng.uniform(18, 32) * ppm
    barrel_w = rng.uniform(5.5, 8.5) * ppm
    shaft_len = rng.uniform(15, 38) * ppm
    shaft_w = rng.uniform(3, 4.5) * ppm
    flight_len = rng.uniform(24, 36) * ppm
    flight_w = rng.uniform(0.25, 1.0) * rng.uniform(22, 30) * ppm
    p0 = tip
    p1 = tip + d * steel
    p2 = p1 + d * barrel_len
    p3 = p2 + d * shaft_len
    p4 = p3 + d * flight_len
    m = _canvas(img)
    _capsule(m, p0, p1, max(1.2 * ppm, 1.5))
    _paint(img, m, (170, 170, 175), rng, shade=0.2)
    m = _canvas(img)
    _capsule(m, p1, p2, barrel_w * 0.8, barrel_w)
    col = BARREL[rng.integers(len(BARREL))]
    _shadow(img, m, (3, 4), 0.35, rng)
    _paint(img, m, col, rng, shade=0.45, texture=0.02)
    for t in np.linspace(0.15, 0.85, int(rng.integers(3, 8))):
        c = p1 + (p2 - p1) * t
        cv2.line(img, tuple(int(v) for v in c - n * barrel_w / 2.2), tuple(int(v) for v in c + n * barrel_w / 2.2), tuple(int(v * 0.6) for v in col), 1, cv2.LINE_AA)
    m = _canvas(img)
    _capsule(m, p2, p3, shaft_w)
    _paint(img, m, BARREL[rng.integers(len(BARREL))], rng, shade=0.3)
    m = _canvas(img)
    quad = np.int32([p3 + n * shaft_w * 0.4, p4 + n * flight_w / 2, p4 - n * flight_w / 2, p3 - n * shaft_w * 0.4])
    cv2.fillConvexPoly(m, quad, 255, cv2.LINE_AA)
    _shadow(img, m, (3, 4), 0.25, rng)
    _paint(img, m, FLIGHT[rng.integers(len(FLIGHT))], rng, shade=0.2, texture=0.05)
    if rng.random() < 0.5:
        m = _canvas(img)
        mid = (p3 + p4) / 2
        cv2.fillConvexPoly(m, np.int32([mid + n * flight_w / 4 - d * flight_len / 6, mid + n * flight_w / 4 + d * flight_len / 6,
                                        mid - n * flight_w / 4 + d * flight_len / 6, mid - n * flight_w / 4 - d * flight_len / 6]), 255, cv2.LINE_AA)
        _paint(img, m, FLIGHT[rng.integers(len(FLIGHT))], rng, shade=0.1)


def draw_hand(img, target, ang, u, rng, gesture=None):
    """A hand whose fingertips reach `target` (px); it enters from behind along direction ang (radians); u is about 0.57 palm-width units."""
    d = np.array([np.cos(ang), np.sin(ang)])
    n = np.array([-d[1], d[0]])
    T = np.float64(target)
    skin = np.float32(SKIN[rng.integers(len(SKIN))]) * rng.uniform(0.85, 1.1) + rng.normal(0, 6, 3)
    skin = np.clip(skin, 0, 255)
    gesture = gesture or ("pinch", "point", "flat", "fist")[rng.integers(4)]
    palm_c = T - d * u * rng.uniform(1.7, 2.2)
    # forearm and sleeve go back past the image edge
    m = _canvas(img)
    _capsule(m, palm_c - d * u * 0.5, palm_c - d * u * 3.2, u * 1.25, u * 1.45)
    _shadow(img, m, (4, 6), 0.35, rng)
    _paint(img, m, skin * 0.97, rng, shade=0.25)
    if rng.random() < 0.5:
        m = _canvas(img)
        _capsule(m, palm_c - d * u * 2.4, palm_c - d * u * 9, u * 1.6, u * 1.9)
        _paint(img, m, CLOTH[rng.integers(len(CLOTH))], rng, shade=0.3, texture=0.05)
    else:
        m = _canvas(img)
        _capsule(m, palm_c - d * u * 3.1, palm_c - d * u * 9, u * 1.45, u * 1.7)
        _paint(img, m, skin * 0.97, rng, shade=0.25)
    m = _canvas(img)
    cv2.ellipse(m, tuple(int(v) for v in palm_c), (int(u * 1.05), int(u * 0.8)), float(np.degrees(ang)), 0, 360, 255, -1, cv2.LINE_AA)
    _paint(img, m, skin, rng, shade=0.3)

    def finger(base, tip, w):
        mm = _canvas(img)
        _capsule(mm, base, tip, w, w * 0.8)
        _shadow(img, mm, (3, 4), 0.25, rng)
        _paint(img, mm, skin * rng.uniform(0.93, 1.05), rng, shade=0.35)

    front = palm_c + d * u * 0.8
    if gesture == "pinch":
        finger(front + n * u * 0.4, T + n * u * 0.06, u * 0.34)
        finger(front - n * u * 0.55, T - n * u * 0.06, u * 0.38)
        curled = (0.0, -0.35, 0.7)
    elif gesture == "point":
        finger(front + n * u * 0.3, T, u * 0.34)
        curled = (-0.1, -0.5, 0.75)
    elif gesture == "flat":
        for k, off in enumerate((-0.6, -0.2, 0.2, 0.6)):
            tipk = T + d * u * rng.uniform(-0.3, 0.3) + n * u * off * 1.1
            finger(front + n * u * off, tipk, u * 0.3)
        curled = ()
        finger(palm_c - n * u * 0.8, palm_c - n * u * 1.0 + d * u * 1.2, u * 0.4)
    else:
        m2 = _canvas(img)
        cv2.ellipse(m2, tuple(int(v) for v in T - d * u * 0.5), (int(u * 1.0), int(u * 1.05)), float(np.degrees(ang)), 0, 360, 255, -1, cv2.LINE_AA)
        _paint(img, m2, skin, rng, shade=0.35)
        curled = ()
    for off in curled:
        m = _canvas(img)
        cv2.ellipse(m, tuple(int(v) for v in front + n * u * off - d * u * 0.15), (int(u * 0.3), int(u * 0.3)), 0, 0, 360, 255, -1, cv2.LINE_AA)
        _paint(img, m, skin * 0.92, rng, shade=0.4)


def _dart_groups(img, from_mm, ppm, rng, records=None):
    """Darts as singles, tight clusters or one behind another; returns the list of tip pixels."""
    base = rng.uniform(0, 2 * np.pi)
    tips = []
    mode = ("single", "cluster", "behind", "scatter")[rng.choice(4, p=[0.2, 0.35, 0.3, 0.15])]
    r = np.sqrt(rng.uniform(0, 1)) * 160
    t = rng.uniform(0, 2 * np.pi)
    c = np.array([r * np.cos(t), r * np.sin(t)])
    n = {"single": 1, "scatter": int(rng.integers(2, 4)), "cluster": int(rng.integers(2, 4)), "behind": 2}[mode]
    for i in range(n):
        if mode == "scatter":
            rr = np.sqrt(rng.uniform(0, 1)) * 160
            tt = rng.uniform(0, 2 * np.pi)
            p, ang = np.array([rr * np.cos(tt), rr * np.sin(tt)]), base + rng.normal(0, 0.25)
        elif mode == "cluster":
            p, ang = c + rng.normal(0, 2.0, 2), base + rng.normal(0, 0.3)
        elif mode == "behind":
            axis = np.array([np.cos(base), np.sin(base)])
            p, ang = c + axis * i * rng.uniform(4, 26) / max(ppm, 0.5) * ppm + rng.normal(0, 0.8, 2), base + rng.normal(0, 0.05)
        else:
            p, ang = c, base + rng.normal(0, 0.2)
        tip = _to_px(from_mm, p[0], p[1])
        tips.append(tip)
        if records is not None:
            records.append((tip, ang))
        draw_dart(img, tip, ang, ppm, rng)
    return tips, base


def occlude(img, from_mm, rng, hands=True, darts=True, records=None):
    """Paint random hands / darts over img (BGR uint8, modified and returned).

    `records` (a list) collects (tip pixel, flight angle in radians) of every dart drawn."""
    ppm, centre = _px_per_mm(from_mm)
    if not 0.3 < ppm < 6:
        return img
    kind = rng.choice(["both", "darts", "hand", "twohands"], p=[0.45, 0.2, 0.25, 0.1])
    tips = []
    if darts and kind in ("both", "darts"):
        tips, base = _dart_groups(img, from_mm, ppm, rng, records)
    if hands and kind in ("both", "hand", "twohands"):
        for h in range(2 if kind == "twohands" else 1):
            if tips and rng.random() < 0.75:
                target = tips[rng.integers(len(tips))] + rng.normal(0, 3 * ppm, 2)
            else:
                rr = np.sqrt(rng.uniform(0, 1)) * 150
                tt = rng.uniform(0, 2 * np.pi)
                target = _to_px(from_mm, rr * np.cos(tt), rr * np.sin(tt))
            away = np.arctan2(target[1] - centre[1], target[0] - centre[0]) + np.pi  # hands usually come from outside the board
            ang = (away + rng.normal(0, 0.9)) % (2 * np.pi) if rng.random() < 0.7 else rng.uniform(0, 2 * np.pi)
            draw_hand(img, target, ang + np.pi, 170 * ppm * rng.uniform(0.16, 0.27), rng)
    return img
