"""Held-out check on click-labelled phone photos: tip error and scoring agreement, raw vs refined.

    python eval_phone_labels.py dart.pt photos_dir labels.json tipA.pt [tipB.pt ...] [--val 25]
"""
import json
import math
import os
import sys

import cv2
import numpy as np
import torch

sys.path.insert(0, os.path.dirname(__file__))
import board_labels as bl  # noqa: E402
import board_model as bm  # noqa: E402
import dart_model as dm  # noqa: E402
import eval_phone_fixes as ev  # noqa: E402
import sections  # noqa: E402
import train_tip_refine as tr  # noqa: E402

SIZE = 512


def main():
    args = sys.argv[1:]
    nval = 25
    if "--val" in args:
        i = args.index("--val")
        nval = int(args[i + 1])
        del args[i:i + 2]
    score_ckpt = None
    if "--score" in args:
        i = args.index("--score")
        score_ckpt = args[i + 1]
        del args[i:i + 2]
    sn = None
    if score_ckpt:
        import train_dart_score as ds
        sn = ds.ScoreNet()
        sn.load_state_dict(torch.load(score_ckpt, map_location="cpu"))
        sn.eval()
    dart_ckpt, photos, labels, tips = args[0], args[1], args[2], args[3:]
    dn = dm.DartNet()
    dn.load_state_dict(torch.load(dart_ckpt, map_location="cpu")["model"])
    dn.eval()
    tms = []
    for t in tips:
        m = tr.TipRefine()
        m.load_state_dict(torch.load(t, map_location="cpu")["model"])
        m.eval()
        tms.append(m)
    data = json.load(open(labels))
    names = sorted(k for k, v in data.items() if v["to_photo"] is not None and v["tips"])[-nval:]
    errs = [[] for _ in range(1 + len(tms))]
    ok = [0] * (1 + len(tms))
    n = 0
    score_ok = {"at raw tip": 0, "at refined tip": 0}
    for f in names:
        img = cv2.imread(os.path.join(photos, f))
        hgt, wid = img.shape[:2]
        lb = bl.letterbox_matrix(wid, hgt, SIZE)
        canvas = cv2.warpPerspective(img, lb, (SIZE, SIZE), borderValue=(114, 114, 114))
        x = torch.from_numpy(cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float().div(255)[None]
        with torch.no_grad():
            out = dn(x)[0]
        mm, cls = bm.decode(out)
        h = bm.fit_homography(mm, cls, SIZE)
        if h is None:
            continue
        to_photo = np.linalg.inv(lb) @ np.linalg.inv(h)
        det = [bl.apply(h, [[tx, ty]])[0][0] for tx, ty, sc, _ in dm.decode_tips(out, 0.4, SIZE)]
        for lab in data[f]["tips"]:
            if not det:
                continue
            pm = min(det, key=lambda p: math.hypot(p[0] - lab[0], p[1] - lab[1]))
            if math.hypot(pm[0] - lab[0], pm[1] - lab[1]) > 15:
                continue
            n += 1
            truth = ev.name_of(lab)
            preds = [pm] + [ev.refine(m, img, to_photo, pm)[0] for m in tms]
            for j, p in enumerate(preds):
                errs[j].append(math.hypot(p[0] - lab[0], p[1] - lab[1]))
                ok[j] += ev.name_of(p) == truth
            if sn is not None:
                to_mm = h @ lb
                for key, p in (("at raw tip", pm), ("at refined tip", preds[-1])):
                    m = ds.crop_matrix(to_mm, p)
                    crop = cv2.warpPerspective(img, m, (ds.WIN, ds.WIN), flags=cv2.INTER_LINEAR, borderValue=(114, 114, 114))
                    cx = torch.from_numpy(crop[:, :, ::-1].copy()).permute(2, 0, 1).float().div(255)[None]
                    pos = torch.tensor([[p[0] / 170.0, p[1] / 170.0, math.hypot(*p) / 170.0]], dtype=torch.float32)
                    with torch.no_grad():
                        lg, _ = sn(cx, pos)
                    score_ok[key] += str(sections.name_of(int(lg.argmax(1)[0]))) == truth
    for j, label in enumerate(["raw DartNet"] + tips):
        e = np.array(errs[j])
        print(f"{label:40s} n={n} median={np.median(e):.2f}mm p90={np.quantile(e, .9):.2f}mm within2mm={np.mean(e < 2):.2f} score-correct={ok[j]}/{n}")


    if sn is not None:
        for key, v in score_ok.items():
            print(f"ScoreNet {key:20s} score-correct={v}/{n}")


if __name__ == "__main__":
    main()
