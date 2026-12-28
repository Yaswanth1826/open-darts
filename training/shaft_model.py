"""Two-frame dart contact and shaft votes in aligned, 640-pixel board coordinates."""
import torch
from torch import nn
import torch.nn.functional as F

STRIDE = 4
REACH = 40.
NEAR = 8.


def layer(n, m, stride=1, kernel=3):
    return nn.Sequential(nn.Conv2d(n, m, kernel, stride, 0 if kernel == stride else 1, bias=False),
                         nn.BatchNorm2d(m), nn.ReLU(inplace=True))


class ShaftNet(nn.Module):
    """Each cell votes for an entry point from the tip neighbourhood and from the barrel."""
    def __init__(self):
        super().__init__()
        self.local = nn.Sequential(layer(3, 16, 4, 4), layer(16, 20))
        self.context = nn.Sequential(layer(20, 32, 2), layer(32, 32), layer(32, 32),
                                     layer(32, 32), layer(32, 32))
        self.head = nn.Sequential(layer(52, 24), nn.Conv2d(24, 6, 1))

    def forward(self, pair):
        delta = pair[:, 1:2] - pair[:, :1]
        local = self.local(torch.cat((pair[:, 1:2], delta, delta.abs()), 1))
        wide = F.interpolate(self.context(local), scale_factor=2, mode="nearest")
        return self.head(torch.cat((local, wide), 1))


def grid(out):
    x = torch.arange(out.shape[3], device=out.device, dtype=out.dtype)
    y = torch.arange(out.shape[2], device=out.device, dtype=out.dtype)
    return (torch.stack(torch.meshgrid(x, y, indexing="xy")) + .5) * STRIDE - .5


def vote_loss(head, support, offset):
    # Focal weighting for the many empty cells. Offset supervision covers every
    # positive cell, so votes can land between pixels or outside the visible metal.
    logit = head[:, 0] - 3
    loss = F.binary_cross_entropy_with_logits(logit, support.float(), reduction="none")
    loss *= (logit.sigmoid() - support.float()).square()
    error = F.smooth_l1_loss(head[:, 1:], offset, reduction="none", beta=.1).sum(1)
    return (loss + 2 * error * support).sum() / support.sum().clamp(min=len(head))


def objective(out, point, positive, direction):
    toward = point[:, :, None, None] - grid(out)
    distance2 = toward.square().sum(1)
    near = positive[:, None, None] & (distance2 < NEAR**2)
    # The direction points from the labelled contact toward the changed barrel.
    # An ambiguous axis (zero vector) gives no positive shaft supervision.
    axis = direction[:, :, None, None]
    along = -(toward * axis).sum(1)
    across = (toward[:, 0] * axis[:, 1] - toward[:, 1] * axis[:, 0]).abs()
    shaft = positive[:, None, None] & (along > 10) & (along < REACH) & (across < 5)
    return (vote_loss(out[:, :3], near, toward / NEAR)
            + .6 * vote_loss(out[:, 3:], shaft, toward / REACH))
