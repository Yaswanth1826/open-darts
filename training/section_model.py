"""SectionNet: reads the board sections and finds the new darts from a before/after pair of flattened boards.

Input   [N, 6, S, S]  before RGB then after RGB, both flattened (sections.flatten), pixels 0..1.
Output  [N, 31, S/2, S/2] logits:
            0..6   ring   (off board, double bull, single bull, inner single, treble, outer single, double)
            7..26  sector (the 20 numbers, clockwise from the 20 at the top; only meaningful in the four rings)
            27     new dart tip heat (the dart that is in "after" and not in "before")
            28     dart tip heat for every dart in "after"
            29, 30 sub-cell tip offset (x, y), read at a tip cell
The score of a dart is the ring and sector read at its tip; no millimetre geometry is involved.

Plain convolutions, concat, nearest upsample and depth-to-space only, so it converts to TFLite and runs on the GPU delegate.
"""
import torch
import torch.nn as nn
import torch.nn.functional as F

RING_CLASSES = 7
SECTOR_CLASSES = 20
OUT_CHANNELS = RING_CLASSES + SECTOR_CLASSES + 4
NEW_HEAT = RING_CLASSES + SECTOR_CLASSES
ANY_HEAT = NEW_HEAT + 1
OFFSET = ANY_HEAT + 1  # two channels: where the tip is inside its cell, in cells from the cell centre (about -0.5..0.5)
WIDTHS = (24, 32, 64, 96, 128, 160)


def block(cin, cout, stride=1):
    return nn.Sequential(nn.Conv2d(cin, cout, 3, stride, 1, bias=False), nn.BatchNorm2d(cout), nn.ReLU(inplace=True))


class SectionNet(nn.Module):
    def __init__(self, widths=WIDTHS):
        super().__init__()
        w = widths
        # 6 picture channels + 3 difference + 2 coordinate channels (where in the view a pixel is)
        self.stem = block(11, w[0], 2)
        self.enc1 = nn.Sequential(block(w[0], w[1], 2), block(w[1], w[1]))
        self.enc2 = nn.Sequential(block(w[1], w[2], 2), block(w[2], w[2]))
        self.enc3 = nn.Sequential(block(w[2], w[3], 2), block(w[3], w[3]), block(w[3], w[3]))
        self.enc4 = nn.Sequential(block(w[3], w[4], 2), block(w[4], w[4]), block(w[4], w[4]))
        self.enc5 = nn.Sequential(block(w[4], w[5], 2), block(w[5], w[5]))
        self.dec4 = block(w[5] + w[4], w[4])
        self.dec3 = block(w[4] + w[3], w[3])
        self.dec2 = block(w[3] + w[2], w[2])
        self.dec1 = block(w[2] + w[1], 32)
        self.head = nn.Conv2d(32, OUT_CHANNELS * 4, 1)
        self.shuffle = nn.PixelShuffle(2)  # 1/4 resolution -> 1/2
        nn.init.constant_(self.head.bias[NEW_HEAT * 4:OFFSET * 4], -4.6)  # tips are rare: start the heat at about 1%

    def forward(self, x):
        n, _, h, w = x.shape
        diff = (x[:, 3:6] - x[:, 0:3]).abs()
        ys = torch.linspace(-1, 1, h, device=x.device, dtype=x.dtype).view(1, 1, h, 1).expand(n, 1, h, w)
        xs = torch.linspace(-1, 1, w, device=x.device, dtype=x.dtype).view(1, 1, 1, w).expand(n, 1, h, w)
        s0 = self.stem(torch.cat([x, diff, xs, ys], 1))
        s1 = self.enc1(s0)
        s2 = self.enc2(s1)
        s3 = self.enc3(s2)
        s4 = self.enc4(s3)
        s5 = self.enc5(s4)
        up = lambda t: F.interpolate(t, scale_factor=2, mode="nearest")
        d4 = self.dec4(torch.cat([up(s5), s4], 1))
        d3 = self.dec3(torch.cat([up(d4), s3], 1))
        d2 = self.dec2(torch.cat([up(d3), s2], 1))
        d1 = self.dec1(torch.cat([up(d2), s1], 1))
        return self.shuffle(self.head(d1))


def decode(out, heat_threshold=0.5):
    """Dart tips and the section read at each, per picture.

    out: [N, 29, H, W] logits. Returns one list per picture of (x, y, strength, ring, sector) with x, y in output cells.
    """
    heat = torch.sigmoid(out[:, NEW_HEAT])
    peaks = (heat == F.max_pool2d(heat[:, None], 3, 1, 1)[:, 0]) & (heat >= heat_threshold)
    ring = out[:, :RING_CLASSES].argmax(1)
    sector = out[:, RING_CLASSES:NEW_HEAT].argmax(1)
    refine = out.shape[1] > OFFSET + 1
    found = []
    for i in range(out.shape[0]):
        ys, xs = torch.nonzero(peaks[i], as_tuple=True)
        found.append([(float(x) + 0.5 + (float(out[i, OFFSET, y, x].clamp(-0.75, 0.75)) if refine else 0.0),
                       float(y) + 0.5 + (float(out[i, OFFSET + 1, y, x].clamp(-0.75, 0.75)) if refine else 0.0),
                       float(heat[i, y, x]), int(ring[i, y, x]), int(sector[i, y, x]))
                      for x, y in zip(xs, ys)])
    return found


def load_weights(net, state):
    """Load a state dict; an older checkpoint without the offset channels keeps its rows and the new ones start fresh."""
    own = net.state_dict()
    state = dict(state)
    for key, value in state.items():
        if key in own and own[key].shape != value.shape:
            merged = own[key].clone()
            merged[:value.shape[0]] = value
            state[key] = merged
    net.load_state_dict(state)


def parameter_count(model):
    return sum(p.numel() for p in model.parameters())


if __name__ == "__main__":
    net = SectionNet().eval()
    x = torch.rand(1, 6, 384, 384)
    with torch.no_grad():
        y = net(x)
    print("params", parameter_count(net), "out", tuple(y.shape))
