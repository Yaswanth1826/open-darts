"""Audit the V4 source index before sampling or exporting any training data."""
import argparse
from collections import Counter
import json
from pathlib import Path

import cv2
import numpy as np

from audit_camera_side import horizontal_ratio
from eval_real import apply, to_mm_matrix
from from_captures import closest_pair_mm, load_meta
from prepare_v4 import lines, queue_item, save


def side(corners):
    try:
        ratio = horizontal_ratio(corners)
    except (ValueError, TypeError, IndexError, np.linalg.LinAlgError, cv2.error):
        return "unknown"
    if ratio > 1.20:
        return "left_over_20pct"
    if ratio > 1.04:
        return "left_4_to_20pct"
    if ratio < 1 / 1.20:
        return "right_over_20pct"
    if ratio < 1 / 1.04:
        return "right_4_to_20pct"
    return "middle"


def review_reasons(row):
    """Heuristics for human review, never corrections to the original labels."""
    if row["state"] != "reviewed":
        return ["invalid contact bounds"] if row["state"] == "invalid" else []
    darts = row["darts"]
    reasons = []
    if len(darts) > 3:
        reasons.append("more than three contacts")
    contacts = apply(to_mm_matrix(row["corners"]), darts)
    if len(contacts) and np.linalg.norm(contacts, axis=1).max() > 230:
        reasons.append("check far mark beyond 230 mm")
    gap = closest_pair_mm(row["corners"], darts)
    if gap is not None and gap < 1.5:
        reasons.append("contacts within 1.5 mm")
    if row["note"].startswith("fix-"):
        capture = load_meta(row["path"]) or {}
        center = (capture.get("fix") or {}).get("nowPixel")
        if center and any(np.linalg.norm(np.asarray(point) - center) < .01 for point in darts):
            reasons.append("matches correction center exactly")
    return reasons


def audit(folder):
    def records(name):
        with (folder / name).open(encoding="utf-8") as file:
            return [json.loads(line) for line in file]
    rows = records("photos.jsonl")
    train = records("train.jsonl")
    if not train or train != [r for r in rows if r["split"] == "train" and r["state"] == "reviewed"]:
        raise ValueError("Inconsistent training manifest")
    keys = {r["pixels"] for r in train}
    if len(keys) != len(train) or keys.intersection(
            r.get("pixels") for r in rows if r["split"] != "train" and r["state"] != "legacy_overlap"):
        raise ValueError("Duplicate training pixels or split overlap")
    counts, pending, recheck, priority = Counter(), Counter(), [], []
    for row in train:
        counts[side(row["corners"])] += 1
    reserved, verify, sides = [], [], Counter()
    for row in rows:
        if row["split"] == "reserve" and row["state"] in ("reviewed", "invalid"):
            reasons = review_reasons(row)
            if reasons:
                verify.append(dict(path=row["path"], score=len(reasons), reasons=reasons, manual_contacts=True))
            else:
                reserved.append(row)
                sides[side(row["corners"])] += 1
        if row["state"] == "review":
            meta = load_meta(row["path"]) or {}
            view = side(meta.get("corners"))
            pending[view] += 1
            item = queue_item(row)
            # Fixes first, then geometry. Older versions could miss the mirror flag.
            item["score"] = 1 + 4 * row["note"].startswith("fix-") + 2 * view.startswith("left_")
            item["reasons"].append("camera estimate " + view)
            priority.append(item)
        if row["split"] == "train" and (row["state"] == "invalid" or (
                row["state"] == "reviewed" and len(row["darts"]) > 3)):
            reason = "check contact bounds" if row["state"] == "invalid" else "check more than three marks"
            recheck.append(dict(path=row["path"], score=1, reasons=[reason], manual_contacts=True))
    save(folder / "recheck.json", recheck)
    save(folder / "priority.json", sorted(priority, key=lambda x: -x["score"]))
    # This file is still reserved. A future split must consider entire games,
    # including their video frames and adjacent captures.
    lines(folder / "reserve_checked.jsonl", reserved)
    save(folder / "reserve_recheck.json", verify)
    summary = dict(reviewed_train=counts, review_camera_estimates=pending, recheck=len(recheck),
                   reserve_checked=len(reserved), reserve_contacts=sum(len(row["darts"]) for row in reserved),
                   reserve_views=sides, reserve_recheck=len(verify))
    save(folder / "audit.json", summary)
    return summary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=Path("models/dataset_v4"))
    print(json.dumps(audit(parser.parse_args().out), indent=2))
