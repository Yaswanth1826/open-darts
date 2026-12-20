"""Evaluate a SectionNet checkpoint on the Holdout pairs with a per-error breakdown.

python training\\eval_sections.py models\\sectionnet\\section_best.pt --val models\\pairs\\val.jsonl --root .
"""
import argparse
from collections import Counter

import numpy as np
import torch
from torch.utils.data import DataLoader

import sections
from section_data import PairDataset, collate
from section_model import SectionNet, decode, load_weights
from section_track import confirm
from train_sections import MATCH_MM, read_name


MATCH_CONFIRM_MM = 10.0


def ring_of(name):
    if name in ("DB", "SB"):
        return name
    return name[0]


@torch.no_grad()
def run(net, datasets, size, threshold, batch, looks=1):
    mm_per_cell = 1 / sections.px_per_mm(size // 2)
    rows, empty, phantoms, phantom_pairs = [], 0, 0, 0
    def pairs():
        loaders = [DataLoader(ds, batch, num_workers=0, collate_fn=collate) for ds in datasets]
        for batches in zip(*loaders):
            per_look = [decode(net(x).float(), threshold) for (x, *_), _ in batches]
            for k, meta in enumerate(batches[0][1]):
                if looks > 1:
                    yield [(px, py, 1.0, ring, sector) for px, py, ring, sector in confirm([look[k] for look in per_look], mm_per_cell, match_mm=MATCH_CONFIRM_MM)], meta
                else:
                    yield per_look[0][k], meta

    if True:
        for peaks, meta in pairs():
            truth = meta["new"]
            used = set()
            fps = 0
            for (px, py, conf, ring, sector) in sorted(peaks, key=lambda p: -p[2]):
                best, best_d = None, MATCH_MM
                for i, (tx, ty) in enumerate(truth):
                    d = np.hypot(px - tx, py - ty) * mm_per_cell
                    if i not in used and d <= best_d:
                        best, best_d = i, d
                if best is None:
                    fps += 1
                    continue
                used.add(best)
                mm = sections.view_to_mm([px, py], size // 2)
                rows.append((meta["new_truth"][best], read_name(ring, sector), sections.score_of(*mm), best_d, meta["moved_px"], sections.wire_distance_mm(*mm)))
            for i in range(len(truth)):
                if i not in used:
                    rows.append((meta["new_truth"][i], None, None, None, meta["moved_px"], None))
            if not truth:
                empty += 1
                phantom_pairs += fps > 0
            phantoms += fps
    return rows, empty, phantoms, phantom_pairs


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ckpt")
    parser.add_argument("--val", default="models/pairs/val.jsonl")
    parser.add_argument("--root", default=".")
    parser.add_argument("--jitter", type=float, default=0.0)
    parser.add_argument("--threshold", type=float, default=0.5)
    parser.add_argument("--batch", type=int, default=16)
    parser.add_argument("--looks", type=int, default=1, help="confirm darts over this many looks (each with its own drift)")
    parser.add_argument("--limit", type=int, default=None)
    args = parser.parse_args()

    state = torch.load(args.ckpt, map_location="cpu")
    size = state.get("size", 384)
    net = SectionNet()
    load_weights(net, state["model"])
    net.eval()
    print("checkpoint epoch %s, input %d" % (state.get("epoch"), size))
    datasets = [PairDataset(args.val, args.root, size, False, args.jitter, seed=1 + i, limit=args.limit) for i in range(args.looks)]
    rows, empty, phantoms, phantom_pairs = run(net, datasets, size, args.threshold, args.batch, args.looks)

    found = [r for r in rows if r[1] is not None]
    total = len(rows)
    right = [r for r in found if r[0] == r[1]]
    geom_right = [r for r in found if r[0] == r[2]]
    print("\njitter %.1f mm | darts %d | found %d (%.1f%%) | right %d (%.1f%% of all, %.1f%% of found)"
          % (args.jitter, total, len(found), 100 * len(found) / total, len(right), 100 * len(right) / total, 100 * len(right) / max(1, len(found))))
    print("geometry on the same tips: right %.1f%% of found | phantoms %d over %d empty pairs (%d pairs affected)"
          % (100 * len(geom_right) / max(1, len(found)), phantoms, empty, phantom_pairs))

    print("tip error median %.1f mm, 90th percentile %.1f mm" % tuple(np.percentile([r[3] for r in found], [50, 90])))
    print("\nhybrid (geometry, except the picture decides within M mm of a wire), right of found:")
    for margin in (0, 1, 2, 3, 4, 6, 8, 12, 99):
        ok = sum(r[0] == sections.hybrid_score(r[2], r[1], r[5], margin) for r in found)
        print("  M=%-3d %.1f%%" % (margin, 100 * ok / max(1, len(found))), end="")
    print()
    print("\nby true ring (found / right-of-found / missed):")
    for ring in ("S", "D", "T", "SB", "DB"):
        group = [r for r in rows if ring_of(r[0]) == ring]
        got = [r for r in group if r[1] is not None]
        if group:
            print("  %-3s %4d darts  found %5.1f%%  read right %5.1f%%  geometry right %5.1f%%"
                  % (ring, len(group), 100 * len(got) / len(group), 100 * sum(r[0] == r[1] for r in got) / max(1, len(got)),
                     100 * sum(r[0] == r[2] for r in got) / max(1, len(got))))

    wrong = [r for r in found if r[0] != r[1]]
    same_number = sum(r[0][1:] == r[1][1:] for r in wrong if r[0][0] in "SDT" and r[1][0] in "SDT")
    same_ring = sum(ring_of(r[0]) == ring_of(r[1]) for r in wrong)
    print("\nwrong reads %d: right number wrong ring %d | right ring wrong number %d" % (len(wrong), same_number, same_ring))
    print("most common confusions:", Counter((r[0], r[1]) for r in wrong).most_common(12))
    moved = [r for r in rows if r[4] > 6]
    if moved:
        print("camera moved: %d darts, found %.1f%%" % (len(moved), 100 * sum(r[1] is not None for r in moved) / len(moved)))


if __name__ == "__main__":
    main()

