"""Turns the corrections a player made in the app (the 'fix' entry in a photo's JPEG comment) into labels.

When a dart is deleted or changed the app saves a photo with {"was", "now", "wasPixel", "nowPixel"}: the wrongly read dart is
removed from the app's darts and the corrected one added, which gives a labelled photo (and a hard negative) for free.
The other darts in the photo are the app's own reading, so run audit_labels.py / label_photos.py --queue over the result before training.

    python fixes_to_labels.py ../Screenshots/Training/Training151226 [--dry]
Writes <photo>.labels.json (with "auto_fix": true, not "reviewed") next to each fix photo that has no labels yet.
"""
import argparse
import json
import math
import os

from from_captures import labels_path, load_meta, photos_in

NEAR_PX = 6.0


def near(a, b):
    return math.hypot(a[0] - b[0], a[1] - b[1])


def corrected(meta):
    """The dart pixels after applying the player's correction, or None when the photo cannot be labelled from it."""
    fix = meta.get("fix")
    if not fix:
        return None
    darts = [list(d) for d in meta["darts"]]
    was, now = fix.get("wasPixel"), fix.get("nowPixel")
    if was is not None:
        hit = min(darts, key=lambda d: near(d, was), default=None)
        if hit is not None and near(hit, was) <= NEAR_PX:
            darts.remove(hit)
    if now is not None and all(near(d, now) > NEAR_PX for d in darts):
        darts.append(list(now))
    return darts


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folder")
    parser.add_argument("--dry", action="store_true")
    args = parser.parse_args()
    made = kept = unusable = 0
    for photo in photos_in(args.folder):
        meta = load_meta(photo)
        if not meta or not meta.get("fix") or len(meta.get("corners", [])) != 4:
            continue
        if os.path.exists(labels_path(photo)):
            kept += 1
            continue
        darts = corrected(meta)
        if darts is None or len(darts) > 3:
            unusable += 1
            continue
        made += 1
        if not args.dry:
            with open(labels_path(photo), "w") as f:
                json.dump({"corners": meta["corners"], "darts": darts, "skip": False, "auto_fix": True}, f)
    print(f"{made} labelled from corrections, {kept} already had labels, {unusable} unusable")


if __name__ == "__main__":
    main()
