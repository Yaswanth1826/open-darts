"""Click-label dart tips on phone photos so the tip refiner can learn the user's camera.

    python label_phone_tips.py dart.pt tip.pt photos_dir labels.json

For every dart DartNet finds, a 6x zoom opens at the spot (rings drawn thin):
    left click  = the exact spot where the metal tip meets the board
    space       = accept the green cross (the refiner's guess)
    x           = not a dart tip
    u           = undo the last answer
    q           = save and quit (run again to continue where you stopped)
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
import train_tip_refine as tr  # noqa: E402

SIZE = 512
ZOOM = 6
HALF = 60


def candidates(dn, tn, img):
    hgt, wid = img.shape[:2]
    lb = bl.letterbox_matrix(wid, hgt, SIZE)
    canvas = cv2.warpPerspective(img, lb, (SIZE, SIZE), borderValue=(114, 114, 114))
    x = torch.from_numpy(cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float().div(255)[None]
    with torch.no_grad():
        out = dn(x)[0]
    mm, cls = bm.decode(out)
    h = bm.fit_homography(mm, cls, SIZE)
    if h is None:
        return None, []
    to_photo = np.linalg.inv(lb) @ np.linalg.inv(h)
    tips = []
    for tx, ty, sc, _ in dm.decode_tips(out, 0.4, SIZE):
        pm = bl.apply(h, [[tx, ty]])[0][0]
        back, logit, _ = ev.refine(tn, img, to_photo, pm)
        tips.append((back, logit))
    return to_photo, tips


def main():
    dart_ckpt, tip_ckpt, photos, out_path = sys.argv[1:5]
    dn = dm.DartNet()
    dn.load_state_dict(torch.load(dart_ckpt, map_location="cpu")["model"])
    dn.eval()
    tn = tr.TipRefine()
    tn.load_state_dict(torch.load(tip_ckpt, map_location="cpu")["model"])
    tn.eval()
    data = json.load(open(out_path)) if os.path.exists(out_path) else {}
    files = sorted(f for f in os.listdir(photos) if f.lower().endswith(".jpg"))
    cv2.namedWindow("tip", cv2.WINDOW_AUTOSIZE)
    click = {}

    def on_mouse(event, x, y, flags, param):
        if event == cv2.EVENT_LBUTTONDOWN:
            click["p"] = (x, y)

    cv2.setMouseCallback("tip", on_mouse)
    done_count = sum(len(v["tips"]) for v in data.values())
    for f in files:
        if f in data:
            continue
        img = cv2.imread(os.path.join(photos, f))
        to_photo, tips = candidates(dn, tn, img)
        if to_photo is None:
            data[f] = {"to_photo": None, "tips": []}
            continue
        entry = {"to_photo": to_photo.tolist(), "tips": []}
        inv = np.linalg.inv(to_photo)
        answers = {}
        k = 0
        while k < len(tips):
            mm, logit = tips[k]
            o = bl.apply(to_photo, [mm])[0][0]
            x0, y0 = int(o[0]) - HALF, int(o[1]) - HALF
            pad = cv2.copyMakeBorder(img, HALF * 2, HALF * 2, HALF * 2, HALF * 2, cv2.BORDER_CONSTANT, value=(114, 114, 114))
            crop = pad[y0 + HALF * 2:y0 + HALF * 4, x0 + HALF * 2:x0 + HALF * 4]
            big = cv2.resize(crop, None, fx=ZOOM, fy=ZOOM, interpolation=cv2.INTER_CUBIC)
            for r in (6.35, 15.9, 97, 105, 99, 107, 162, 170):
                ang = np.linspace(0, 2 * math.pi, 360)
                q = bl.apply(to_photo, np.stack([r * np.cos(ang), r * np.sin(ang)], 1))[0]
                q = ((q - [x0, y0]) * ZOOM).astype(np.int32)
                cv2.polylines(big, [q], True, (0, 255, 255) if r in (6.35, 15.9, 99, 107, 162, 170) else (255, 160, 0), 1, cv2.LINE_AA)
            c = (int((o[0] - x0) * ZOOM), int((o[1] - y0) * ZOOM))
            for j, (omm, _) in enumerate(tips):
                if j == k:
                    continue
                oo = bl.apply(to_photo, [omm])[0][0]
                cc = (int((oo[0] - x0) * ZOOM), int((oo[1] - y0) * ZOOM))
                if 0 <= cc[0] < big.shape[1] and 0 <= cc[1] < big.shape[0]:
                    cv2.circle(big, cc, 14, (160, 160, 160), 2)
                    cv2.putText(big, f"other dart ({'done' if j < k else 'later'})", (cc[0] + 18, cc[1]), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (200, 200, 200), 1)
            for lab in answers.values():
                if lab is None:
                    continue
                lo = bl.apply(to_photo, [lab])[0][0]
                lc = (int((lo[0] - x0) * ZOOM), int((lo[1] - y0) * ZOOM))
                cv2.circle(big, lc, 6, (0, 0, 255), -1)
            cv2.circle(big, c, 22, (0, 255, 0), 3)
            cv2.drawMarker(big, c, (0, 255, 0), cv2.MARKER_CROSS, 24, 1)
            cv2.rectangle(big, (0, 0), (big.shape[1], 52), (0, 90, 0), -1)
            cv2.putText(big, f"{f}   dart {k + 1} of {len(tips)} in this photo  -  label the GREEN-CIRCLED one only", (8, 20), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (255, 255, 255), 1)
            cv2.putText(big, f"click=tip  space=accept cross  x=no dart  u=undo  q=quit    (total labelled {done_count})", (8, 42), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (255, 255, 255), 1)
            click.clear()
            step = 1
            while True:
                cv2.imshow("tip", big)
                key = cv2.waitKey(30) & 0xFF
                if "p" in click:
                    px = np.array([x0 + click["p"][0] / ZOOM, y0 + click["p"][1] / ZOOM])
                    answers[k] = bl.apply(inv, [px])[0][0].tolist()
                    break
                if key == ord(" "):
                    answers[k] = [float(mm[0]), float(mm[1])]
                    break
                if key == ord("x"):
                    answers[k] = None
                    break
                if key == ord("u") and k > 0:
                    answers.pop(k - 1, None)
                    step = -1
                    break
                if key == ord("q"):
                    json.dump(data, open(out_path, "w"))
                    print("saved", sum(len(v["tips"]) for v in data.values()), "tips in", len(data), "photos")
                    return
            k = max(0, k + step)
        entry["tips"] = [v for _, v in sorted(answers.items()) if v is not None]
        done_count += len(entry["tips"])
        data[f] = entry
        json.dump(data, open(out_path, "w"))
    print("all photos done:", sum(len(v["tips"]) for v in data.values()), "tips")


if __name__ == "__main__":
    main()
