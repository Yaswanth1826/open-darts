"""Train the experimental local temporal detector. Only loads training crops."""
import argparse
import json
from pathlib import Path
import time

import cv2
import numpy as np
import torch

from shaft_model import ShaftNet, objective
from shaft_detect import load_net
from shaft_data import CROP
from shaft_depth import insert_deeper

WINDOW = 96
ANGLE = np.linspace(0, 2 * np.pi, 72, endpoint=False, dtype=np.float32)
RAYS = np.stack([np.cos(ANGLE), np.sin(ANGLE)], 1)
SAMPLES = RAYS[:, None] * np.arange(10, 43, 2, dtype=np.float32)[None, :, None]


def shaft_direction(pair, point):
    """Weak training target from sustained change along a ray, independent of flight colour."""
    diff = cv2.absdiff(pair[0], pair[1])
    energy = cv2.blur(diff, (5, 5))
    samples = cv2.remap(energy, SAMPLES + np.asarray(point, np.float32), None, cv2.INTER_LINEAR)
    score = np.minimum(samples, 90).mean(1)
    k = score.argmax()
    if score[k] < 18 or score[k] - np.median(score) < 10:
        return np.zeros(2, np.float32)
    return RAYS[k]


def augment(images, target, rng, variable_depth=False):
    # No crop centre is provided to the network. The contact can occur anywhere
    # in the central area during training. Inference also works on entire boards.
    positive = target is not None
    xy = np.array(target if positive else [CROP / 2] * 2, np.float32)
    origin = np.clip(np.round(xy).astype(int) - rng.integers(24, 73, size=2), 0, CROP-WINDOW)
    x, y = origin
    pair = images[:, y:y+WINDOW, x:x+WINDOW].copy()
    xy -= origin
    axis = shaft_direction(images, target) if positive else np.zeros(2, np.float32)
    # Restore a randomly offset patch of old board, so the end of the visible
    # shaft no longer coincides with the entry. Avoid encoding the answer in a
    # centred circle. The same operation also occurs on negative examples.
    mode = rng.random()
    if variable_depth and positive and mode < .32:
        pair[1] = insert_deeper(pair, xy, axis, rng.uniform(4, 16))
    elif mode < .48:
        mask = np.zeros((WINDOW, WINDOW), np.uint8)
        center = tuple(np.round(xy + rng.uniform(-5, 5, 2)).astype(int))
        cv2.ellipse(mask, center, tuple(rng.integers(4, 18, 2)), rng.uniform(0, 180), 0, 360, 1, -1)
        np.copyto(pair[1], pair[0], where=mask.astype(bool))
    if rng.random() < .5:
        matrix = np.eye(2, 3, dtype=np.float32)
        matrix[:, 2] = rng.uniform(-2, 2, 2)
        pair[0] = cv2.warpAffine(pair[0], matrix, (WINDOW, WINDOW), borderMode=cv2.BORDER_REPLICATE)
    for i in range(2):
        if rng.random() < .5:
            pair = np.flip(pair, axis=2-i)
            xy[i] = WINDOW - 1 - xy[i]
            axis = axis.copy()
            axis[i] *= -1
    return pair, xy, positive, axis


def train(args):
    torch.manual_seed(73)
    torch.set_num_threads(args.threads)
    cv2.setNumThreads(1)
    rng = np.random.default_rng(73)
    data = np.load(args.data / "train.npy", mmap_mode="r")
    targets = [r["target"] for r in json.loads((args.data / "train.json").read_text())]
    assert data.shape == (len(targets), 2, CROP, CROP)
    if args.hard:
        # Keep each mined crop in the original frame order. It depicts either
        # a steady board or a removal. The entire window is a negative.
        hard = np.load(args.hard, mmap_mode="r")
        if hard.ndim != 4 or hard.shape[1:] != data.shape[1:]:
            raise ValueError("Invalid mined crop shape")
        targets.extend([None] * len(hard))
    args.output.mkdir(parents=True, exist_ok=False)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    net = load_net(args.init).train() if args.init else ShaftNet()
    net = net.to(device, memory_format=torch.channels_last)
    print(sum(p.numel() for p in net.parameters()), "parameters on", device, flush=True)
    optimizer = torch.optim.AdamW(net.parameters(), lr=.001 if args.init else .003)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, args.epochs, eta_min=.0004)
    for epoch in range(1, args.epochs+1):
        start = time.perf_counter()
        order = rng.permutation(len(data))[:args.samples]
        if args.hard:
            order = np.concatenate((order, np.arange(len(data), len(targets))))
            rng.shuffle(order)
        losses = []
        for i in range(0, len(order), args.batch):
            batch = [augment(data[j] if j < len(data) else hard[j-len(data)], targets[j], rng,
                             args.variable_depth) for j in order[i:i+args.batch]]
            pair, xy, positive, axis = [torch.as_tensor(np.stack(v), device=device) for v in zip(*batch)]
            out = net(pair.contiguous(memory_format=torch.channels_last).float().div_(255))
            loss = objective(out, xy, positive, axis)
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            optimizer.step()
            losses.append(loss.item())
        scheduler.step()
        print(epoch, round(np.mean(losses), 4), round(time.perf_counter()-start, 1), "seconds", flush=True)
        torch.save(net.state_dict(), args.output / f"epoch-{epoch}.pt")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--variable-depth", action="store_true")
    parser.add_argument("--init", type=Path, help="Local ShaftNet weights")
    parser.add_argument("--hard", type=Path, help="Negative crops from mine_shaft.py")
    parser.add_argument("--epochs", type=int, default=8)
    parser.add_argument("--samples", type=int, default=8000, help="Random training examples per epoch")
    parser.add_argument("--batch", type=int, default=64)
    parser.add_argument("--threads", type=int, default=4)
    train(parser.parse_args())
