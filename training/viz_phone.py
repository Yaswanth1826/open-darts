"""Draws what DartNet sees on phone photos: fitted rings/wires and the tips with their scores.

    python viz_phone.py ckpt out_dir photo1.jpg photo2.jpg ...
"""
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
import sections  # noqa: E402

SIZE = 512


def main():
    ckpt, out_dir, photos = sys.argv[1], sys.argv[2], sys.argv[3:]
    os.makedirs(out_dir, exist_ok=True)
    model = dm.DartNet()
    model.load_state_dict(torch.load(ckpt, map_location="cpu")["model"])
    model.eval()
    for p in photos:
        img = cv2.imread(p)
        hgt, wid = img.shape[:2]
        lb = bl.letterbox_matrix(wid, hgt, SIZE)
        canvas = cv2.warpPerspective(img, lb, (SIZE, SIZE), borderValue=(114, 114, 114))
        x = torch.from_numpy(cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float().div(255)[None]
        with torch.no_grad():
            out = model(x)[0]
        mm, cls = bm.decode(out)
        h = bm.fit_homography(mm, cls, SIZE)
        vis = img.copy()
        if h is None:
            cv2.putText(vis, "no board", (30, 60), cv2.FONT_HERSHEY_SIMPLEX, 1.5, (0, 0, 255), 3)
        else:
            to_photo = np.linalg.inv(lb) @ np.linalg.inv(h)
            for r, col in ((6.35, (255, 255, 0)), (15.9, (255, 255, 0)), (99, (0, 255, 255)), (107, (0, 255, 255)), (162, (0, 255, 255)), (170, (0, 255, 255))):
                ang = np.linspace(0, 2 * math.pi, 180)
                pts = np.stack([r * np.cos(ang), r * np.sin(ang)], 1)
                q = bl.apply(to_photo, pts)[0].astype(np.int32)
                cv2.polylines(vis, [q], True, col, 1, cv2.LINE_AA)
            for k in range(20):
                a = math.radians(k * 18 + 9)
                seg = np.array([[15 * math.sin(a), -15 * math.cos(a)], [170 * math.sin(a), -170 * math.cos(a)]])
                q = bl.apply(to_photo, seg)[0].astype(np.int32)
                cv2.line(vis, tuple(q[0]), tuple(q[1]), (255, 0, 255), 1, cv2.LINE_AA)
            for tx, ty, sc, _ in dm.decode_tips(out, 0.4, SIZE):
                pm = bl.apply(h, [[tx, ty]])[0][0]
                name = sections.class_of_mm(np.array([pm[0]]), np.array([pm[1]]))[0]
                q = bl.apply(np.linalg.inv(lb), [[tx, ty]])[0][0]
                cv2.circle(vis, (int(q[0]), int(q[1])), 5, (0, 0, 255), 2)
                cv2.putText(vis, f"{name} r={math.hypot(*pm):.0f}", (int(q[0]) + 8, int(q[1])), cv2.FONT_HERSHEY_SIMPLEX, 0.7, (0, 0, 255), 2)
        cv2.imwrite(os.path.join(out_dir, os.path.basename(p)), vis)


if __name__ == "__main__":
    main()
