"""DartNet: BoardNet plus dart-tip heads, one network for the board AND the darts (no YOLOX, no calibration).

Output [N, 95, S/4, S/4]: the 90 BoardNet channels (see board_model.py) and
    90        tip heat   (peak = a dart tip is in this cell)
    91, 92    tip offset (dx, dy in cells from the cell centre, -0.5..0.5, read at the peak)
    93, 94    flight axis (unit vector in the image, from the tip towards the flight; read at the peak)
The tip pixel plus the board homography fitted from the position map gives the board millimetres, so the score needs no
calibration: sections.class_of_mm(homography(tip)). Does not touch BoardNet, DartNet (old) or SectionNet code.
"""
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

import board_model as bm

TIP = 90
OFF = slice(91, 93)
AXIS = slice(93, 95)
OUT_CHANNELS = 95
STRIDE = 4
SIGMA = 1.2  # cells


class DartNet(bm.BoardNet):
    def __init__(self):
        super().__init__()
        self.head = nn.Conv2d(48, OUT_CHANNELS, 1)
        nn.init.constant_(self.head.bias[bm.HEAT_SLICE], -4.6)
        nn.init.constant_(self.head.bias[TIP], -4.6)

    def load_board(self, state):
        """Start from BoardNet weights: everything is copied, the head's first 90 channels too (the new ones stay as initialised)."""
        own = self.state_dict()
        for k, v in state.items():
            if k.startswith("head."):
                own[k][:v.shape[0]] = v
            elif k in own and own[k].shape == v.shape:
                own[k] = v
        self.load_state_dict(own)


def tip_targets(tips, axes, size):
    """tips [(x, y)] in input pixels, axes [angle or None]; returns heat [1,G,G], off [2,G,G], axis [2,G,G], off_mask [G,G], axis_mask [G,G]."""
    g = size // STRIDE
    heat = np.zeros((1, g, g), np.float32)
    off = np.zeros((2, g, g), np.float32)
    axis = np.zeros((2, g, g), np.float32)
    om = np.zeros((g, g), np.float32)
    am = np.zeros((g, g), np.float32)
    r = int(SIGMA * 3) + 1
    for (x, y), ang in zip(tips, axes):
        x, y = x / STRIDE, y / STRIDE
        cx, cy = int(np.floor(x)), int(np.floor(y))
        if not (0 <= cx < g and 0 <= cy < g):
            continue
        for yy in range(max(0, cy - r), min(g, cy + r + 1)):
            for xx in range(max(0, cx - r), min(g, cx + r + 1)):
                v = np.exp(-(((xx - cx) ** 2 + (yy - cy) ** 2) / (2 * SIGMA ** 2)))
                if v > heat[0, yy, xx]:
                    heat[0, yy, xx] = v
        off[:, cy, cx] = (x - (cx + 0.5), y - (cy + 0.5))
        om[cy, cx] = 1
        if ang is not None:
            axis[:, cy, cx] = (np.cos(ang), np.sin(ang))
            am[cy, cx] = 1
    return heat, off, axis, om, am


def dart_loss(out, heat, off, axis, om, am, w_tip=1.0, w_off=2.0, w_axis=0.5):
    tip = bm.heat_focal(out[:, TIP:TIP + 1], heat)
    n = om.sum().clamp(min=1)
    lo = (F.l1_loss(out[:, OFF], off, reduction="none").sum(1) * om).sum() / n
    a = F.normalize(out[:, AXIS], dim=1)
    la = ((1 - (a * axis).sum(1)) * am).sum() / am.sum().clamp(min=1)
    return w_tip * tip + w_off * lo + w_axis * la, {"tip": tip.item(), "off": lo.item(), "axis": la.item()}


def decode_tips(out, thresh=0.4, size=512):
    """Tips of one output [95, G, G] (numpy/torch): list of (x_px, y_px, score, axis_angle) in input pixels, best first."""
    out = torch.as_tensor(out).float()
    p = torch.sigmoid(out[TIP])[None, None]
    peak = (p == F.max_pool2d(p, 3, 1, 1)) & (p > thresh)
    ys, xs = torch.nonzero(peak[0, 0], as_tuple=True)
    res = []
    for y, x in zip(ys.tolist(), xs.tolist()):
        dx, dy = out[OFF][:, y, x].clamp(-0.6, 0.6).tolist()
        ax, ay = out[AXIS][:, y, x].tolist()
        res.append(((x + 0.5 + dx) * STRIDE, (y + 0.5 + dy) * STRIDE, float(p[0, 0, y, x]), float(np.arctan2(ay, ax))))
    return sorted(res, key=lambda r: -r[2])
