"""Train the experimental temporal detector locally or on a CUDA machine."""
import argparse
import json
from pathlib import Path
import time

import cv2
import numpy as np
import torch

from contact_pairs import SIZE, SCALE, ADD
from contact_model import ContactNet, objective, decode
from sections import score_of


def obscure(images, point, radius):
    """Simulate missing contact evidence with the corresponding earlier board pixels."""
    x, y = np.round((.5 + point * SCALE) * SIZE - .5).astype(int)
    mask = np.zeros((SIZE, SIZE), np.uint8)
    cv2.circle(mask, (int(x), int(y)), radius, 1, -1)
    np.copyto(images[1], images[0], where=mask.astype(bool))


class Pairs(torch.utils.data.Dataset):
    def __init__(self, path, split, stress=False):
        self.rows = json.loads((path / f"{split}.json").read_text())
        self.images = np.load(path / f"{split}.npy", mmap_mode="r")
        if self.images.shape != (len(self.rows), 2, SIZE, SIZE):
            raise ValueError("Pair count or size mismatch")
        self.train = split == "train"
        self.stress = stress

    def __len__(self):
        return len(self.rows)

    def __getitem__(self, i):
        _, _, kind, point = self.rows[i]
        xy = np.array(point or [0, 0], np.float32)
        images = self.images[i].copy()
        if self.train:
            if np.random.rand() < .5:
                images = images[:, :, ::-1].copy()
                xy[0] *= -1
            if np.random.rand() < .5:
                images = images[:, ::-1].copy()
                xy[1] *= -1
            # Drift only the reference. The current contact stays at its labelled position.
            shift = np.eye(2, 3, dtype=np.float32)
            shift[:, 2] = np.random.uniform(-1.25, 1.25, 2)
            images[0] = cv2.warpAffine(images[0], shift, (SIZE, SIZE), borderMode=cv2.BORDER_REPLICATE)
            if np.random.rand() < .35:
                p = xy if point else np.random.uniform(-130, 130, 2)
                obscure(images, p, np.random.randint(2, 7))
        elif self.stress and point:
            obscure(images, xy, 4)
        return torch.from_numpy(images), torch.from_numpy(xy), kind == ADD


def batches(dataset, batch_size, device):
    loader = torch.utils.data.DataLoader(dataset, batch_size=batch_size, shuffle=dataset.train)
    for pair, xy, positive in loader:
        yield pair.to(device).float().div_(255), xy.to(device), positive.to(device)


@torch.inference_mode()
def evaluate(model, data, batch, device):
    model.eval()
    distances = []
    hits = wrong = misses = extras = 0
    for pair, xy, positive in batches(data, batch, device):
        predicted, confidence = decode(model(pair))
        for p, q, actual, prob in zip(xy.cpu().numpy(), predicted.cpu().numpy(),
                                      positive.cpu().numpy(), confidence.cpu().numpy()):
            if not actual:
                extras += int(prob >= .5)
            elif prob < .5:
                misses += 1
            else:
                distances.append(np.linalg.norm(p - q))
                if score_of(*p) == score_of(*q):
                    hits += 1
                else:
                    wrong += 1
    return dict(correct=hits, wrong=wrong, missed=misses, false_on_negative=extras,
                median_mm=round(float(np.median(distances)), 2) if distances else None)


def run(args):
    np.random.seed(42)
    torch.manual_seed(42)
    torch.set_num_threads(args.threads)
    cv2.setNumThreads(1)
    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    train = Pairs(args.data, "train")
    val = Pairs(args.data, "val")
    masked = Pairs(args.data, "val", stress=True)
    model = ContactNet().to(device, memory_format=torch.channels_last)
    print(device, sum(p.numel() for p in model.parameters()), "parameters", flush=True)
    optimizer = torch.optim.AdamW(model.parameters(), lr=.004)
    best = -float("inf")
    for epoch in range(1, args.epochs + 1):
        start = time.perf_counter()
        model.train()
        losses = []
        for pair, xy, positive in batches(train, args.batch, device):
            optimizer.zero_grad(set_to_none=True)
            out = model(pair.contiguous(memory_format=torch.channels_last))
            loss = objective(out, pair, xy, positive)
            loss.backward()
            optimizer.step()
            losses.append(loss.item())
        stats = evaluate(model, val, args.batch, device)
        stress = evaluate(model, masked, args.batch, device)
        print(epoch, round(time.perf_counter() - start, 1), round(np.mean(losses), 3),
              "val", stats, "masked", stress, flush=True)
        quality = stats["correct"] - stats["false_on_negative"]
        if quality > best:
            best = quality
            torch.save(dict(model=model.state_dict(), epoch=epoch, val=stats, stress=stress),
                       args.data / "best.pt")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("--epochs", type=int, default=10)
    parser.add_argument("--batch", type=int, default=16)
    parser.add_argument("--threads", type=int, default=4)
    run(parser.parse_args())
