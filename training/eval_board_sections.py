"""Per-bucket evaluation of a whole-board section checkpoint (CPU is fine).

    python eval_board_sections.py ckpt.pt [--res 384] [--extra extra_items.json] [--limit 400] [--json out.json]

Reports, per source (own / deepdarts / dartscribe) and per difficulty bucket (bsec_buckets): exact-board accuracy, precision, recall,
and for empty boards the phantom rate. It also reports exact count accuracy of the count head on boards with darts in one section.
Needs the same data as training (BOARD_PACK or models/pack2 for the own held-out sets).
"""
import argparse
import collections
import json

import numpy as np
import torch
from torch.utils.data import DataLoader

import board_data
import bsec_buckets
import train_board_sections as t


def evaluate_items(model, items, limit, workers):
    if limit:
        keep = np.random.default_rng(0).permutation(len(items))[:limit]
        items = [items[i] for i in keep]
    ds = t.Boards(items, False)
    buckets = [bsec_buckets.item_bucket(it) for it in items]
    stats = collections.defaultdict(lambda: collections.Counter())
    i = 0
    with torch.no_grad():
        for x, pres, cnt, _ in DataLoader(ds, 32, num_workers=workers):
            lp, lc, _ = model(x)
            pred = lp.sigmoid() > 0.5
            truth = pres > 0.5
            pc = lc.round().clamp(0, 3)
            for j in range(len(x)):
                for name in (buckets[i], "ALL"):
                    s = stats[name]
                    s["n"] += 1
                    s["exact"] += int(bool((pred[j] == truth[j]).all()))
                    s["tp"] += int((pred[j] & truth[j]).sum())
                    s["pp"] += int(pred[j].sum())
                    s["tt"] += int(truth[j].sum())
                    s["count_ok"] += int(bool((pc[j][truth[j]] == cnt[j][truth[j]]).all()))
                    s["phantom"] += int(not truth[j].any() and pred[j].any())
                i += 1
    out = {}
    for name, s in stats.items():
        out[name] = {"n": s["n"], "exact": round(s["exact"] / s["n"], 4), "prec": round(s["tp"] / max(s["pp"], 1), 4),
                     "rec": round(s["tp"] / max(s["tt"], 1), 4), "count_ok": round(s["count_ok"] / s["n"], 4)}
        if name == "empty":
            out[name]["phantom"] = round(s["phantom"] / s["n"], 4)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("ckpt")
    ap.add_argument("--res", type=int, default=384)
    ap.add_argument("--extra", default=None)
    ap.add_argument("--limit", type=int, default=400)
    ap.add_argument("--workers", type=int, default=4)
    ap.add_argument("--json", default=None)
    a = ap.parse_args()
    t.set_res(a.res)
    model = t.BoardSections()
    model.load_state_dict(torch.load(a.ckpt, map_location="cpu"))
    model.eval()
    m = board_data.manifest_v2()
    sets = {"own": [dict(it, src="own") for k, v in m.items() if "val" in k for it in v]}
    if a.extra:
        ex = json.load(open(a.extra))
        for src in ("deepdarts", "dartscribe"):
            sets[src] = [i for i in ex if i["src"] == src and i["split"] == "test"]
    report = {}
    for src, items in sets.items():
        report[src] = evaluate_items(model, items, a.limit, a.workers)
        print("==", src, len(items), "boards")
        for name in ("ALL",) + bsec_buckets.BUCKETS:
            if name in report[src]:
                print("  %-13s %s" % (name, json.dumps(report[src][name])))
    if a.json:
        json.dump(report, open(a.json, "w"), indent=1)


if __name__ == "__main__":
    main()
