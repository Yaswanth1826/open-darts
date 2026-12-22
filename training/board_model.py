"""BoardNet: reads where every pixel is on the dartboard, so no calibration clicks are needed.

Input   [N, 3, S, S]   RGB 0..1 (any camera, board anywhere in the frame).
Output  [N, 90, S/4, S/4]:
            0, 1    board position of the cell in units of MM_SCALE mm (x right, y down, the bull at 0, 0, the 20 at the top)
            2..84   section class (0 = off board, 1 DB, 2 SB, 3 + 4 * sector + ring), 83 logits
            85..89  heat of the bull and of the wire crossings of the treble inner, treble outer, double inner, double outer edges
The position map is the calibration: a homography fitted to it (fit_homography) maps any photo pixel, e.g. a dart tip, to
millimetres on the board, and sections.class_of_mm turns that into S/D/T and the number. The class head is an independent
second reading (the same idea as SectionNet) used as a cross-check near wires.

Plain convolutions, concat, nearest upsample only, so it converts to TFLite like SectionNet. Does not touch dartnet or SectionNet.
"""
import cv2
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F

import board_labels as bl
import sections

CLASSES = sections.NUM_CLASSES  # 83
OUT_CHANNELS = 2 + CLASSES + 5
MM_SLICE = slice(0, 2)
CLS_SLICE = slice(2, 2 + CLASSES)
HEAT_SLICE = slice(2 + CLASSES, OUT_CHANNELS)
WIDTHS = (24, 32, 64, 96, 128, 160)


def block(cin, cout, stride=1):
    return nn.Sequential(nn.Conv2d(cin, cout, 3, stride, 1, bias=False), nn.BatchNorm2d(cout), nn.ReLU(inplace=True))


class BoardNet(nn.Module):
    def __init__(self, widths=WIDTHS):
        super().__init__()
        w = widths
        self.stem = block(3, w[0], 2)
        self.enc1 = nn.Sequential(block(w[0], w[1], 2), block(w[1], w[1]))  # stride 4
        self.enc2 = nn.Sequential(block(w[1], w[2], 2), block(w[2], w[2]))  # 8
        self.enc3 = nn.Sequential(block(w[2], w[3], 2), block(w[3], w[3]), block(w[3], w[3]))  # 16
        self.enc4 = nn.Sequential(block(w[3], w[4], 2), block(w[4], w[4]), block(w[4], w[4]))  # 32
        self.enc5 = nn.Sequential(block(w[4], w[5], 2), block(w[5], w[5]), block(w[5], w[5]))  # 64: sees the whole board and its numbers
        self.dec4 = block(w[5] + w[4], w[4])
        self.dec3 = block(w[4] + w[3], w[3])
        self.dec2 = block(w[3] + w[2], w[2])
        self.dec1 = block(w[2] + w[1], 48)
        self.head = nn.Conv2d(48, OUT_CHANNELS, 1)
        nn.init.constant_(self.head.bias[HEAT_SLICE], -4.6)  # crossings are rare: start the heat at about 1%

    def forward(self, x):
        s1 = self.enc1(self.stem(x))
        s2 = self.enc2(s1)
        s3 = self.enc3(s2)
        s4 = self.enc4(s3)
        s5 = self.enc5(s4)
        up = lambda t: F.interpolate(t, scale_factor=2, mode="nearest")
        d4 = self.dec4(torch.cat([up(s5), s4], 1))
        d3 = self.dec3(torch.cat([up(d4), s3], 1))
        d2 = self.dec2(torch.cat([up(d3), s2], 1))
        d1 = self.dec1(torch.cat([up(d2), s1], 1))
        return self.head(d1)


def heat_focal(logits, target, valid_any=None):
    """CenterNet focal loss on gaussian peaks; peaks are cells whose target is >= 0.99."""
    p = torch.sigmoid(logits).clamp(1e-4, 1 - 1e-4)
    pos = (target >= 0.99).float()
    neg = 1 - pos
    loss = -(pos * (1 - p) ** 2 * torch.log(p) + neg * (1 - target) ** 4 * p ** 2 * torch.log(1 - p))
    return loss.sum() / pos.sum().clamp(min=1)


def board_loss(out, mm, valid, cls, heat, w_mm=20.0, w_cls=1.0, w_heat=1.0):
    """Position (smooth L1, 2 mm knee so label noise of a pixel or two does not dominate), section class and heat losses."""
    v = valid.float()
    n = v.sum().clamp(min=1)
    pos = (F.smooth_l1_loss(out[:, MM_SLICE], mm, reduction="none", beta=0.02).sum(1) * v).sum() / n
    cl = F.cross_entropy(out[:, CLS_SLICE], cls.clamp(min=0), reduction="none")
    cl = (cl * v).sum() / n
    ht = heat_focal(out[:, HEAT_SLICE], heat)
    total = w_mm * pos + w_cls * cl + w_heat * ht
    return total, {"mm": pos.item(), "cls": cl.item(), "heat": ht.item()}


def fit_homography(mm_map, cls_map, size, max_points=3000, thresh_mm=4.0):
    """Input pixel -> board mm homography fitted (RANSAC) to a predicted position map [2, G, G]; None if too few cells see the board.

    Uses the cells the class head puts on the board, so the background does not vote."""
    g = mm_map.shape[-1]
    stride = size / g
    ys, xs = np.nonzero(cls_map > 0)
    if len(xs) < 40:
        return None
    if len(xs) > max_points:
        pick = np.random.default_rng(0).choice(len(xs), max_points, replace=False)
        xs, ys = xs[pick], ys[pick]
    src = np.stack([(xs + 0.5) * stride, (ys + 0.5) * stride], 1).astype(np.float32)
    dst = (mm_map[:, ys, xs].T * bl.MM_SCALE).astype(np.float32)
    h, _ = cv2.findHomography(src, dst, cv2.RANSAC, thresh_mm)
    return h


def decode(out):
    """(position map [2,G,G] in units of MM_SCALE mm, class map [G,G]) from one network output [OUT_CHANNELS, G, G]."""
    out = out.detach().cpu().numpy() if torch.is_tensor(out) else out
    return out[MM_SLICE], out[CLS_SLICE].argmax(0)
