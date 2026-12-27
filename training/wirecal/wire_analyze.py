"""Runs the offline comparison and writes models/wirecal/results.json (+ prints tables)."""
import json
import sys
from collections import defaultdict

import numpy as np

from . import wire_calib as W
from . import wire_geom as G

D = json.load(open("../models/wirecal/landmarks.json"))
GROSS_MM = 6.0
RING_NAMES = ["bull", "outer bull", "treble in", "treble out", "double in", "double out"]


def pct(a, q):
    return float(np.percentile(a, q)) if len(a) else float("nan")


def stats(e_mm, e_px):
    a = np.abs(e_mm)
    p = np.abs(e_px)
    return {"n": int(len(a)), "med_mm": pct(a, 50), "p95_mm": pct(a, 95), "med_px": pct(p, 50), "p95_px": pct(p, 95)}


def line(name, s):
    return f"  {name:<28} n={s['n']:6d}  med {s['med_mm']:.2f} mm / {s['med_px']:.2f} px   p95 {s['p95_mm']:.2f} mm / {s['p95_px']:.2f} px"


obs = []
for r in D:
    if not r["landmarks"] or r["session"] == 26:
        continue
    obs.append(W.Obs(r))
print("photos", len(obs), "landmarks", sum(len(o.P) for o in obs))

sessions = defaultdict(list)
for o in obs:
    sessions[o.rec["session"]].append(o)


def split_masks(o, kind):
    if kind == "alt":
        a = (o.sector % 2 == 0)
        return a, ~a
    if kind == "far->near":
        a = o.depth < 0.0
        return a, ~a
    if kind == "near->far":
        a = o.depth >= 0.0
        return a, ~a
    raise ValueError


def valid(o, m, model):
    """Landmark residuals on mask m, gross outliers (occluded edge / wrong edge) removed once, identically for every model."""
    return m


results = {}
store = {k: {"mm": [], "px": [], "ring": [], "kind": [], "side": [], "obl": [], "sess": [], "depth": [], "res": [], "ang": [], "nom": []} for k in []}


def collect(name, split, o, model, mask):
    e = model.residual_mm(o)[mask]
    px = e * o.scale[mask]
    key = (name, split)
    s = store.setdefault(key, {"mm": [], "px": [], "ring": [], "kind": [], "side": [], "obl": [], "sess": [], "depth": [], "wireR": [], "sector": []})
    s["mm"].append(e)
    s["px"].append(px)
    s["ring"].append(np.where(o.kind[mask] == 0, o.ring[mask], 6))
    s["kind"].append(o.kind[mask])
    s["side"].append(o.side[mask])
    s["obl"].append(np.full(mask.sum(), o.rec["oblique"]))
    s["sess"].append(np.full(mask.sum(), o.rec["session"]))
    s["depth"].append(o.depth[mask])
    s["sector"].append(o.sector[mask])


ring_est = {}
for split in ["alt", "far->near", "near->far"]:
    for sid, lst in sorted(sessions.items()):
        fit_masks = []
        test_masks = []
        for o in lst:
            a, b = split_masks(o, split)
            fit_masks.append(a)
            test_masks.append(b)
        # A and A_live need no fit; evaluated on the identical test landmarks
        for o, tm in zip(lst, test_masks):
            collect("A reviewed corners", split, o, W.Model(o.corners0), tm)
            if o.app is not None:
                collect("A_live app corners", split, o, W.Model(o.app), tm)
        fl = [o.subset(m) for o, m in zip(lst, fit_masks)]
        mB, _, _ = W.fit(fl)
        for o, m, tm in zip(lst, mB, test_masks):
            collect("B corners refit", split, o, m, tm)
        m1, r1, _ = W.fit(fl, free_rings=True)
        for o, m, tm in zip(lst, m1, test_masks):
            collect("C1 +ring radii", split, o, m, tm)
        m2, r2, k2 = W.fit(fl, free_rings=True, free_k=True)
        for o, m, tm in zip(lst, m2, test_masks):
            collect("C2 +radii +lens k", split, o, m, tm)
        if split == "alt":
            ring_est[sid] = {"rings": [float(x) for x in r1], "rings_k": [float(x) for x in r2], "k": float(k2), "obl": lst[0].rec["oblique"]}
    print("done split", split, flush=True)

json.dump(ring_est, open("../models/wirecal/ring_estimates.json", "w"), indent=1)


def cat(key, f):
    return np.concatenate(store[key][f])


names = ["A reviewed corners", "A_live app corners", "B corners refit", "C1 +ring radii", "C2 +radii +lens k"]
out = {}
for split in ["alt", "far->near", "near->far"]:
    print(f"\n=== held-out landmarks, split = {split} ===")
    for n in names:
        key = (n, split)
        if key not in store:
            continue
        mm, px = cat(key, "mm"), cat(key, "px")
        ok = np.abs(mm) < GROSS_MM
        s = stats(mm[ok], px[ok])
        s["gross_frac"] = float(1 - ok.mean())
        out[f"{split}|{n}"] = s
        print(line(n, s), f" gross {100 * s['gross_frac']:.1f}%")

# breakdown for model A and the best fits on the alternating split
for n in names:
    key = (n, "alt")
    mm, px = cat(key, "mm"), cat(key, "px")
    ring, kind, side, obl = cat(key, "ring"), cat(key, "kind"), cat(key, "side"), cat(key, "obl")
    ok = np.abs(mm) < GROSS_MM
    print(f"\n--- {n} (alt split) by landmark type ---")
    for r in range(7):
        m = ok & (ring == r)
        if m.sum() < 20:
            continue
        lab = RING_NAMES[r] if r < 6 else "sector wires"
        s = stats(mm[m], px[m])
        sg = float(np.median(mm[m])) if r < 6 else float("nan")
        out[f"alt|{n}|{lab}"] = s | {"signed_med_mm": sg}
        print(line(lab, s), f" signed median {sg:+.2f} mm" if r < 6 else "")
    for sd, lab in [(0, "far side"), (1, "side/centre"), (2, "near side")]:
        m = ok & (side == sd)
        s = stats(mm[m], px[m])
        out[f"alt|{n}|{lab}"] = s
        print(line(lab, s))
    for lo, hi in [(0.7, 0.78), (0.78, 0.84), (0.84, 0.95)]:
        m = ok & (obl >= lo) & (obl < hi)
        if m.sum() > 50:
            s = stats(mm[m], px[m])
            out[f"alt|{n}|obl {lo}-{hi}"] = s
            print(line(f"obliqueness {lo}-{hi}", s))

# systematic vs perspective-dependent: signed radial ring error against depth for model A
key = ("A reviewed corners", "alt")
mm, depth, ring, kind = cat(key, "mm"), cat(key, "depth"), cat(key, "ring"), cat(key, "kind")
print("\n--- model A signed ring error: mean offset (systematic) and slope against depth along the near direction (perspective) ---")
for r in range(6):
    m = (ring == r) & (np.abs(mm) < GROSS_MM)
    # the residual is radial, so the part that depends on direction is |u|-R vs cos(angle to near). depth here = u.near/170 of the *nominal* point
    A = np.c_[np.ones(m.sum()), depth[m]]
    c = np.linalg.lstsq(A, mm[m], rcond=None)[0]
    out[f"sys|{RING_NAMES[r]}"] = {"offset_mm": float(c[0]), "depth_slope_mm_per_R": float(c[1]), "std_mm": float(np.std(mm[m]))}
    print(f"  {RING_NAMES[r]:<11} offset {c[0]:+.2f} mm   depth slope {c[1]:+.2f} mm   (residual sd {np.std(mm[m] - A @ c):.2f})")

# per-session estimated radii
R = np.array([v["rings"] for v in ring_est.values()])
Rk = np.array([v["rings_k"] for v in ring_est.values()])
K = np.array([v["k"] for v in ring_est.values()])
print("\n--- estimated radii per session (C1), median / IQR over", len(R), "sessions; app constants", G.APP_RINGS)
for i, nm in enumerate(RING_NAMES):
    print(f"  {nm:<11} median {np.median(R[:, i]):7.2f}  q25 {np.percentile(R[:, i], 25):7.2f} q75 {np.percentile(R[:, i], 75):7.2f}  app {G.APP_RINGS[i]}")
print(f"  lens k (C2): median {np.median(K):+.3f}  q25 {np.percentile(K, 25):+.3f} q75 {np.percentile(K, 75):+.3f}")
json.dump(out, open("../models/wirecal/results.json", "w"), indent=1)
