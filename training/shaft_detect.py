"""Decode one arrival from spatially agreeing tip and shaft votes. No label inputs."""
import cv2
import numpy as np
import torch

from shaft_model import ShaftNet, STRIDE, NEAR, REACH


def load_net(path):
    model = ShaftNet()
    model.load_state_dict(torch.load(path, map_location="cpu", weights_only=True))
    return model.eval().to(memory_format=torch.channels_last)


def votes(head, reach):
    y, x = np.where(head[0] > 1.)  # focal probability > sigmoid(-2)
    confidence = 1 / (1 + np.exp(3 - head[0, y, x]))
    offset = head[1:, y, x].T
    centers = (np.stack((x, y), 1) + .5) * STRIDE - .5
    return centers + offset * reach, confidence, centers


def decode(out, shaft_weight=.45):
    # At most one new dart per pair. Find a mode before averaging so two
    # competing regions can never put a prediction halfway between darts.
    tip, tip_prob, _ = votes(out[:3], NEAR)
    barrel, barrel_prob, sources = votes(out[3:], REACH)
    xy = np.concatenate((tip, barrel))
    strength = np.concatenate((tip_prob, shaft_weight * barrel_prob))
    if not len(xy) or strength.max() <= 0:
        return None
    h, w = out.shape[1:]
    hist = np.zeros((h, w), np.float32)
    cols, rows = np.floor((xy + .5) / STRIDE).astype(int).T
    ok = (cols >= 0) & (cols < w) & (rows >= 0) & (rows < h)
    if not ok.any():
        return None
    np.add.at(hist, (rows[ok], cols[ok]), strength[ok])
    best = cv2.minMaxLoc(cv2.GaussianBlur(hist, (5, 5), 1, borderType=cv2.BORDER_CONSTANT))[3]
    point = (np.asarray(best) + .5) * STRIDE - .5
    for scale in (6., 4., 3.):
        distance2 = np.sum((xy - point)**2, axis=1)
        weight = strength * np.exp(-.5 * distance2 / scale**2)
        if weight.sum() <= 0:
            return None
        point = np.average(xy, axis=0, weights=weight)
    # Infer direction from the shaft cells which voted for this particular
    # contact. Neither known contact positions nor hand labels enter decoding.
    shaft = weight[len(tip):]
    axis = None
    if shaft.sum() > 0:
        direction = np.average(sources, axis=0, weights=shaft) - point
        length = np.linalg.norm(direction)
        if length >= 10:
            axis = (direction / length).tolist()
    return dict(xy=point.tolist(), support=float(weight.sum()), axis=axis,
                tip=float(weight[:len(tip)].sum()), shaft=float(shaft.sum()))


@torch.inference_mode()
def infer(net, images):
    # A full board may be a read-only view into a memory-mapped archive.
    batch = torch.from_numpy(np.require(images, requirements=["W"])).contiguous(memory_format=torch.channels_last).float().div_(255)
    return net(batch).numpy()


def candidate_window(pair, xy, size=160):
    """Use a stride-aligned window around a detected mark, or search a full board."""
    if xy is None:
        return pair, np.zeros(2, dtype=int)
    h, w = pair.shape[-2:]
    if size % 8 or size < 96 or min(h, w) < size:
        raise ValueError("Window must cover context and align with the output grid")
    start = np.round((np.asarray(xy) - size/2) / 8).astype(int) * 8
    origin = np.clip(start, 0, [w-size, h-size])
    x, y = origin
    return pair[:, y:y+size, x:x+size], origin


def estimate(net, pair, xy=None):
    """Single-frame desktop timing path. The before/after pair must already be aligned."""
    crop, origin = candidate_window(pair, xy)
    hit = decode(infer(net, np.ascontiguousarray(crop[None]))[0])
    if hit is not None:
        hit["xy"] = (origin + hit["xy"]).tolist()
    return hit
