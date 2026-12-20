"""Trains SectionNet on the pairs from build_pairs.py and reports what matters for the app on the val pairs.

    python train_sections.py --train ..\\models\\pairs\\train.jsonl --val ..\\models\\pairs\\val.jsonl --root .. --out ..\\models\\section

On Kaggle (photos and manifests unpacked from pack_pairs.py's zip):
    python train_sections.py --train /kaggle/working/pairs/train.jsonl --val /kaggle/working/pairs/val.jsonl --root /kaggle/working/pairs --out /kaggle/working/out --epochs 30

Val metrics are computed twice, with the corners exact and with a drift of --val-jitter mm, per new dart:
    recall / precision   a new dart found within 12 mm of the real one (phantoms and misses)
    read                 the section read from the picture at the tip equals the real section
    geom                 the section the old way would give: the tip position taken through the (drifted) corners
"""
import argparse
import os
import time

import numpy as np
import torch
import torch.nn.functional as F
from torch.utils.data import DataLoader

import sections
from section_data import IGNORE, PairDataset, collate
from section_model import ANY_HEAT, NEW_HEAT, OFFSET, RING_CLASSES, SectionNet, decode, load_weights, parameter_count

RING_WEIGHT = [0.3, 2.0, 2.0, 1.0, 2.0, 1.0, 2.0]
MATCH_MM = 12.0


def focal_heat(logits, target, pos_weight=None):
    """CenterNet focal loss on heat maps; target is 1 exactly at a tip and a gaussian around it."""
    logits = logits.float()
    pos = (target >= 1.0).float()
    neg_weight = (1 - target) ** 4
    pos_term = pos * (1 - torch.sigmoid(logits)) ** 2 * F.logsigmoid(logits)
    if pos_weight is not None:
        pos_term = pos_term * pos_weight
    loss = -(pos_term + (1 - pos) * neg_weight * torch.sigmoid(logits) ** 2 * F.logsigmoid(-logits))
    return loss.sum() / pos.sum().clamp(min=1.0)


HARD_RINGS = (1, 2, 6)  # double bull, single bull, double: rare and small, so a tip there counts more


def loss_fn(out, ring, sector, heat, ring_w):
    out = out.float()
    near_dart = 1 + 4 * (heat[:, 1] > 0.05).float()  # the section is read at the tip, so count it more there
    # pixels next to a wire (the label changes within 2 px) are where neighbouring numbers get mixed up
    s = sector.float()
    s = torch.where(sector == IGNORE, torch.full_like(s, -1.0), s)[:, None]
    wire = ((F.max_pool2d(s, 5, 1, 2) != -F.max_pool2d(-s, 5, 1, 2))[:, 0]).float()
    near_dart = near_dart * (1 + 2 * wire)
    l_ring = (F.cross_entropy(out[:, :RING_CLASSES], ring, weight=ring_w, reduction="none") * near_dart).mean()
    valid = (sector != IGNORE).float()
    l_sector = (F.cross_entropy(out[:, RING_CLASSES:NEW_HEAT], sector, ignore_index=IGNORE, reduction="none") * near_dart).sum() / valid.sum().clamp(min=1.0)
    hard = sum((ring == r).float() for r in HARD_RINGS)
    l_heat = focal_heat(out[:, NEW_HEAT], heat[:, 0], 1 + 2 * hard) + 0.5 * focal_heat(out[:, ANY_HEAT], heat[:, 1])
    tip = (heat[:, 0] >= 1.0).float()[:, None]
    l_offset = (F.smooth_l1_loss(out[:, OFFSET:OFFSET + 2], heat[:, 2:4], reduction="none", beta=0.1) * tip).sum() / tip.sum().clamp(min=1.0)
    return l_ring + l_sector + 2 * l_heat + l_offset, (l_ring.item(), l_sector.item(), l_heat.item())


def read_name(ring, sector):
    if ring < 3:
        return sections.name_of(ring)
    return sections.name_of(3 + sector * 4 + (ring - 3))


@torch.no_grad()
def evaluate(net, loader, device, size, threshold=0.5):
    net.eval()
    out_size = size // 2
    mm_per_cell = 1 / sections.px_per_mm(out_size)
    c = dict(tp=0, fp=0, fn=0, read=0, geom=0, fp_on_empty=0, empty=0, tp_moved=0, n_moved=0)
    for (x, *_), metas in loader:
        found = decode(net(x.to(device)).float().cpu(), threshold)
        for peaks, meta in zip(found, metas):
            truth = meta["new"]
            c["empty"] += not truth
            c["n_moved"] += len(truth) if meta["moved_px"] > 6 else 0
            used = set()
            for (px, py, _, ring, sector) in sorted(peaks, key=lambda p: -p[2]):
                best, best_d = None, MATCH_MM
                for i, (tx, ty) in enumerate(truth):
                    d = np.hypot(px - tx, py - ty) * mm_per_cell
                    if i not in used and d <= best_d:
                        best, best_d = i, d
                if best is None:
                    c["fp"] += 1
                    c["fp_on_empty"] += not truth
                    continue
                used.add(best)
                c["tp"] += 1
                c["tp_moved"] += meta["moved_px"] > 6
                c["read"] += read_name(ring, sector) == meta["new_truth"][best]
                mm = sections.view_to_mm([px, py], out_size)
                c["geom"] += sections.score_of(*mm) == meta["new_truth"][best]
            c["fn"] += len(truth) - len(used)
    n_truth = c["tp"] + c["fn"]
    return {
        "recall": c["tp"] / max(1, n_truth), "precision": c["tp"] / max(1, c["tp"] + c["fp"]),
        "read": c["read"] / max(1, c["tp"]), "geom": c["geom"] / max(1, c["tp"]),
        "fp_on_empty_rate": c["fp_on_empty"] / max(1, c["empty"]), "recall_moved": c["tp_moved"] / max(1, c["n_moved"]),
        "right": c["read"] / max(1, n_truth), "n": n_truth,
    }


def show(tag, m):
    print("  %-9s recall %.3f precision %.3f | read %.3f geom %.3f | right/all %.3f | phantoms per empty pair %.3f | recall (camera moved) %.3f | n=%d"
          % (tag, m["recall"], m["precision"], m["read"], m["geom"], m["right"], m["fp_on_empty_rate"], m["recall_moved"], m["n"]), flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--train", required=True)
    parser.add_argument("--val", required=True)
    parser.add_argument("--root", default=".")
    parser.add_argument("--out", default="section_out")
    parser.add_argument("--size", type=int, default=384)
    parser.add_argument("--epochs", type=int, default=30)
    parser.add_argument("--batch", type=int, default=32)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--lr", type=float, default=2e-3)
    parser.add_argument("--jitter", type=float, default=2.0, help="mm of corner drift added to training inputs")
    parser.add_argument("--val-jitter", type=float, default=3.0)
    parser.add_argument("--empty-rate", type=float, default=0.2, help="share of training pairs turned into 'nothing thrown' pairs (fewer phantoms)")
    parser.add_argument("--epoch-size", type=int, default=0, help="pairs per epoch, drawn with weights (own photos, bulls and doubles count more); 0 = every pair once")
    parser.add_argument("--limit", type=int, default=None, help="use only this many train pairs (smoke test)")
    parser.add_argument("--val-limit", type=int, default=None)
    parser.add_argument("--resume", default=None)
    parser.add_argument("--device", default="cuda" if torch.cuda.is_available() else "cpu")
    args = parser.parse_args()
    os.makedirs(args.out, exist_ok=True)
    device = torch.device(args.device)

    train = PairDataset(args.train, args.root, args.size, True, args.jitter, limit=args.limit, moved_rate=0.4, empty_rate=args.empty_rate)
    val_exact = PairDataset(args.val, args.root, args.size, False, 0.0, limit=args.val_limit)
    val_drift = PairDataset(args.val, args.root, args.size, False, args.val_jitter, seed=1, limit=args.val_limit)
    if args.epoch_size:
        sampler = torch.utils.data.WeightedRandomSampler(train.sampling_weights(), args.epoch_size, replacement=True)
        loader = DataLoader(train, args.batch, sampler=sampler, num_workers=args.workers, collate_fn=collate, drop_last=True, persistent_workers=args.workers > 0)
    else:
        loader = DataLoader(train, args.batch, shuffle=True, num_workers=args.workers, collate_fn=collate, drop_last=True, persistent_workers=args.workers > 0)
    val_loaders = [(tag, DataLoader(d, args.batch, num_workers=args.workers, collate_fn=collate))
                   for tag, d in (("exact", val_exact), ("drift %.0fmm" % args.val_jitter, val_drift))]

    net = SectionNet().to(device)
    if args.resume:
        load_weights(net, torch.load(args.resume, map_location=device)["model"])
    print("params %.2fM, %d train pairs, %d val pairs, device %s" % (parameter_count(net) / 1e6, len(train), len(val_exact), device), flush=True)
    opt = torch.optim.AdamW(net.parameters(), lr=args.lr, weight_decay=1e-4)
    sched = torch.optim.lr_scheduler.OneCycleLR(opt, args.lr, total_steps=args.epochs * len(loader), pct_start=0.1)
    scaler = torch.amp.GradScaler(enabled=device.type == "cuda")
    ring_w = torch.tensor(RING_WEIGHT, device=device)
    best = -1.0

    for epoch in range(args.epochs):
        net.train()
        started, totals, steps = time.time(), np.zeros(3), 0
        for (x, ring, sector, heat), _ in loader:
            x, ring, sector, heat = (t.to(device, non_blocking=True) for t in (x, ring, sector, heat))
            with torch.autocast(device.type, enabled=device.type == "cuda"):
                out = net(x)
            loss, parts = loss_fn(out, ring, sector, heat, ring_w)
            opt.zero_grad(set_to_none=True)
            scaler.scale(loss).backward()
            scaler.step(opt)
            scaler.update()
            sched.step()
            totals += parts
            steps += 1
        print("epoch %d/%d  ring %.3f sector %.3f heat %.3f  %.0fs" % (epoch + 1, args.epochs, *(totals / max(1, steps)), time.time() - started), flush=True)
        results = {}
        for tag, vl in val_loaders:
            results[tag] = evaluate(net, vl, device, args.size)
            show(tag, results[tag])
        score = results[val_loaders[1][0]]["right"]  # right section found, under drift
        torch.save({"model": net.state_dict(), "size": args.size, "epoch": epoch + 1}, os.path.join(args.out, "section_last.pt"))
        if score > best:
            best = score
            torch.save({"model": net.state_dict(), "size": args.size, "epoch": epoch + 1}, os.path.join(args.out, "section_best.pt"))
            print("  saved best (%.3f)" % best, flush=True)


if __name__ == "__main__":
    main()
