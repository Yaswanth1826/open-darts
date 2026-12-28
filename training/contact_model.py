"""A lightweight temporal contact detector for two already registered board views."""
import math

import torch
from torch import nn
import torch.nn.functional as F

from contact_pairs import SIZE, SCALE

STRIDE = 4
GRID = SIZE // STRIDE
CELL_MM = STRIDE / (SIZE * SCALE)


def conv(n, m, kernel=3, stride=1, groups=1):
    return nn.Sequential(nn.Conv2d(n, m, kernel, stride, 0 if kernel == stride else (kernel - 1) // 2, groups=groups, bias=False),
                         nn.BatchNorm2d(m), nn.ReLU(inplace=True))


def block(n, m, stride=1):
    return nn.Sequential(conv(n, n, 3, stride, n), conv(n, m, 1))


class ContactNet(nn.Module):
    """Output at 1/4 scale: peak, local xy correction, an auxiliary xy displacement per cell."""
    def __init__(self):
        super().__init__()
        self.stem = nn.Sequential(conv(3, 16, 4, 4), block(16, 24))
        self.context = nn.Sequential(block(24, 32, 2), block(32, 48), block(48, 64, 2),
                                     block(64, 64), block(64, 48), conv(48, 24, 1))
        self.head = nn.Sequential(block(48, 32), block(32, 24), nn.Conv2d(24, 5, 1))

    def forward(self, pair):
        before, after = pair[:, :1], pair[:, 1:2]
        delta = after - before
        local = self.stem(torch.cat((after, delta, delta.abs()), 1))
        context = F.interpolate(self.context(local), scale_factor=4, mode="nearest")
        return self.head(torch.cat((local, context), 1))


def grid(device):
    x = torch.arange(GRID, device=device, dtype=torch.float32) + .5
    return torch.stack(torch.meshgrid(x, x, indexing="xy"))[None]


def logits(out):
    # One explicit no-arrival alternative competes with the whole spatial map.
    heat = out[:, 0].flatten(1)
    return torch.cat((heat, heat.new_full((len(out), 1), math.log(GRID * GRID))), 1)


def objective(out, pair, xy, positive):
    target = xy / CELL_MM + GRID / 2
    cell = target.floor().long().clamp(0, GRID - 1)
    index = cell[:, 1] * GRID + cell[:, 0]
    peak = F.cross_entropy(logits(out), torch.where(positive, index, GRID * GRID))
    residual = target - (cell + .5)
    pred = out[:, 1:3].flatten(2)[torch.arange(len(out), device=out.device), :, index]
    offset = F.smooth_l1_loss(pred, residual, reduction="none", beta=.25).sum(1)
    offset = (offset * positive).sum() / positive.sum().clamp(min=1)

    # Weak supervision: changed cells near a new contact learn to point back to it.
    # This includes barrel/shaft evidence and can also include shadows or registration noise.
    displacement = target[:, :, None, None] - grid(out.device)
    changed = F.avg_pool2d((pair[:, 1:] - pair[:, :1]).abs(), STRIDE)[:, 0]
    support = (changed > .08) & (displacement.square().sum(1) < 14**2) & positive[:, None, None]
    error = F.smooth_l1_loss(out[:, 3:5], displacement / 14, reduction="none", beta=.1).sum(1)
    vote = (error * support).sum() / support.sum().clamp(min=1)
    return peak + offset + .5 * vote


def decode(out):
    """Return mm in the unmirrored view (x right, y down), and arrival probability."""
    scores = logits(out).softmax(1)
    best = scores[:, :-1].argmax(1)
    center = torch.stack((best % GRID, best // GRID), 1).float() + .5
    offset = out[:, 1:3].flatten(2)[torch.arange(len(out), device=out.device), :, best]
    return (center + offset.clamp(-.5, .5) - GRID / 2) * CELL_MM, 1 - scores[:, -1]
