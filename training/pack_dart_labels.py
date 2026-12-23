"""Dart-tip labels for the packs of pack_board_photos.py / pack_board_new.py: models/dart_labels.json (small, upload it next to the packs).

    python training/pack_dart_labels.py

Maps each pack photo name ('photos/train_00012.jpg', 'photos2/new_val_0003.jpg') to its reviewed dart tips, scaled the same way
the pack scaled the photo (max side 960). The packs themselves are unchanged, so nothing has to be uploaded again except this file.
"""
import json
import os
import sys

from PIL import Image

sys.path.insert(0, os.path.dirname(__file__))
import board_data  # noqa: E402
import pack_board_new  # noqa: E402


def darts_of(photo, max_side=960):
    with open(photo[:-4] + ".labels.json", encoding="utf-8") as f:
        darts = json.load(f).get("darts") or []
    with Image.open(photo) as im:
        s = min(1.0, max_side / max(im.size))
    return [[d[0] * s, d[1] * s] for d in darts]


def main():
    out = {}
    m = board_data.manifest()
    for split in ("train", "val"):
        for i, e in enumerate(m[split]):
            out["photos/%s_%05d.jpg" % (split, i)] = darts_of(e["photo"])
    train, val, _ = pack_board_new.split(pack_board_new.collect(), 15, 0.25)
    for key, lst in (("new_train", train), ("new_val", val)):
        for i, e in enumerate(lst):
            out["photos2/%s_%04d.jpg" % (key, i)] = darts_of(e["photo"])
    path = os.path.join(board_data.ROOT, "models", "dart_labels.json")
    with open(path, "w", encoding="utf-8") as f:
        json.dump(out, f)
    n = sum(len(v) for v in out.values())
    print("%d photos, %d with darts, %d tips -> %s" % (len(out), sum(1 for v in out.values() if v), n, path))


if __name__ == "__main__":
    main()
