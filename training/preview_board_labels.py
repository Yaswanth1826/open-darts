"""Draw the BoardNet labels over real photos to check them by eye: python training/preview_board_labels.py [N] [--aug]

Writes models/board_preview/*.jpg: left the photo with the section classes tinted and the wire crossings dotted, right the
heat maps. Run from the repo root with the .venv-export python.
"""
import json
import os
import random
import sys

import cv2
import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_labels as bl  # noqa: E402

ROOT = os.path.join(os.path.dirname(__file__), "..")


def reviewed_photos(folder, limit=None, seed=7):
    """Reviewed photos with four corners, in random order; stops after `limit` so a quick check does not read every label file."""
    names = [n for n in os.listdir(folder) if n.endswith(".labels.json")]
    random.Random(seed).shuffle(names)
    found = 0
    for name in names:
        with open(os.path.join(folder, name), encoding="utf-8") as f:
            lab = json.load(f)
        jpg = os.path.join(folder, name[:-len(".labels.json")] + ".jpg")
        if lab.get("reviewed") and not lab.get("skip") and len(lab.get("corners") or []) == 4 and os.path.exists(jpg):
            yield jpg, np.float32(lab["corners"])
            found += 1
            if limit and found >= limit:
                return


def tint(cls):
    rng = np.random.default_rng(1)
    palette = rng.integers(60, 255, (83, 3)).astype(np.uint8)
    out = palette[np.clip(cls, 0, 82)]
    out[cls < 0] = 0
    return out


def main():
    count = int(next((a for a in sys.argv[1:] if a.isdigit()), 6))
    augment = "--aug" in sys.argv
    folder = os.path.join(ROOT, "Screenshots", "Training")
    items = list(reviewed_photos(folder, limit=count))
    out = os.path.join(ROOT, "models", "board_preview")
    os.makedirs(out, exist_ok=True)
    rng = np.random.default_rng(3) if augment else None
    for i, (path, corners) in enumerate(items[:count]):
        image, t = bl.make_sample(cv2.imread(path), corners, 512, rng)
        big = cv2.resize(tint(t["cls"]), (512, 512), interpolation=cv2.INTER_NEAREST)
        left = cv2.addWeighted(image, 0.55, big, 0.45, 0)
        for c, colour in enumerate([(0, 0, 255), (0, 255, 255), (0, 255, 0), (255, 255, 0), (255, 0, 255)]):
            ys, xs = np.where(t["heat"][c] > 0.9)
            for x, y in zip(xs, ys):
                cv2.circle(left, (int(x * bl.STRIDE + 2), int(y * bl.STRIDE + 2)), 3, colour, -1)
        heat = (np.clip(t["heat"].max(0), 0, 1) * 255).astype(np.uint8)
        right = cv2.cvtColor(cv2.resize(heat, (512, 512)), cv2.COLOR_GRAY2BGR)
        cv2.imwrite(os.path.join(out, "%02d_%s.jpg" % (i, os.path.basename(path)[:-4])), np.hstack([left, right]))
    print("wrote", len(items), "previews to", out)


if __name__ == "__main__":
    main()
