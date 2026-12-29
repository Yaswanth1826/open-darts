"""Diagnose channel order on original lossless Android Personal probes without labels.

The candidate is compared with the original float CPU export. Neither a score
correction nor the tracker's decision is an input to any comparison here.
"""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from compare_probes import unmatched
from replay_auto3 import ASSETS, load_net, predict, read_probe, tips


def different(a, b):
    return bool(unmatched(a, b) or unmatched(b, a))


def residual(actual, reference):
    # All anchors, including background. Width and height have an exponential
    # tail and no bearing on the tip coordinates or classifier scores.
    delta = np.abs(actual - reference)
    return dict(xy=float(delta[:, :2].mean()), scores=float(delta[:, 4:].sum()),
                max_score=float(delta[:, 4:].max()), max_xy=float(delta[:, :2].max()))


def evaluate(path, baseline, candidate):
    rgb, meta, raw, _ = read_probe(path)
    if raw is None or raw.size != 8400 * 9:
        raise ValueError(f"{path} lacks the original single-pass tensor")
    phone = raw.reshape(8400, 9)
    normal = predict(baseline, rgb)
    reversed_rgb = predict(baseline, rgb[:, :, ::-1])
    revised = predict(candidate, rgb)
    if any(x.shape != phone.shape or not np.isfinite(x[:, [0, 1, 4, 5, 6, 7, 8]]).all()
           for x in (phone, normal, reversed_rgb, revised)):
        raise ValueError(f"Bad detections in {path}")
    rounded = normal.copy()
    cols = [0, 1, 4, 5, 6, 7, 8]
    rounded[:, cols] = normal[:, cols].astype(np.float16).astype(np.float32)
    p, n, s, c = map(tips, (phone, normal, reversed_rgb, revised))
    logged = [(x*640, y*640, score) for cls, score, x, y in meta["marks"] if cls == 0]
    if len(logged) != len(p) or not np.allclose(sorted(logged), sorted(p), atol=.0002, rtol=0):
        raise ValueError(f"Saved output disagrees with recorded marks in {path}")
    return dict(name=path.name, reflected=meta.get("mirrored"), timing=meta.get("timing"),
                phone_rgb=residual(phone, normal), phone_bgr=residual(phone, reversed_rgb),
                candidate_rgb=residual(revised, normal),
                rgb_difference=different(p, n), bgr_difference=different(p, s),
                rounded_difference=different(n, tips(rounded)), candidate_difference=different(n, c),
                candidate_flips=int(((normal[:, 4] >= .35) != (revised[:, 4] >= .35)).sum()),
                phone_tips=p, rgb_tips=n, bgr_tips=s, candidate_tips=c)


def summary(rows):
    if not rows:
        raise ValueError("No matching phone captures")
    result = dict(frames=len(rows), reflected=sum(bool(r["reflected"]) for r in rows))
    for key in ("rgb_difference", "bgr_difference", "rounded_difference",
                "candidate_difference", "candidate_flips"):
        result[key] = sum(r[key] for r in rows)
    for metric in ("xy", "scores"):
        result["closer_to_bgr_" + metric] = sum(r["phone_bgr"][metric] < r["phone_rgb"][metric] for r in rows)
        for key in ("phone_rgb", "phone_bgr", "candidate_rgb"):
            result[key + "_" + metric + "_median"] = float(np.median([r[key][metric] for r in rows]))
    for metric in ("max_score", "max_xy"):
        result["candidate_" + metric] = max(r["candidate_rgb"][metric] for r in rows)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--original", type=Path, default=ASSETS / "dartnet_personal.tflite")
    parser.add_argument("--candidate", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    original, candidate = load_net(args.original), load_net(args.candidate)
    rows = []
    with args.out.open("w", encoding="utf-8") as f:
        for path in sorted(args.folder.rglob("auto[34567]-*.png")):
            row = evaluate(path, original, candidate)
            rows.append(row)
            print(json.dumps(row, allow_nan=False), file=f, flush=True)
    result = summary(rows)
    for name in ("original", "candidate"):
        result[name + "_sha256"] = hashlib.sha256(getattr(args, name).read_bytes()).hexdigest()
    print(json.dumps(result, indent=2))
    if result["candidate_difference"] or result["candidate_max_score"] > .001 or result["candidate_max_xy"] > .01:
        raise SystemExit("Candidate diverged from the original CPU reference")


if __name__ == "__main__":
    main()
