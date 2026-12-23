"""Turns the click-labelled phone photos (tip_labels.json: board-mm tips + mm->photo matrix) into the per-photo .labels.json that eval_real.py reads.

    python phone_labels_to_eval_real.py photos_dir tip_labels.json out_dir [--val 25]
Writes out_dir/all and out_dir/val (the last --val photos, the ones the tip refiner never saw).
"""
import json
import os
import shutil
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(__file__))
import board_labels as bl  # noqa: E402


def main():
    args = sys.argv[1:]
    nval = 25
    if "--val" in args:
        i = args.index("--val")
        nval = int(args[i + 1])
        del args[i:i + 2]
    photos, labels, out = args
    data = json.load(open(labels))
    names = sorted(k for k, v in data.items() if v["to_photo"] is not None and v["tips"])
    for part, chosen in (("all", names), ("val", names[-nval:])):
        folder = os.path.join(out, part)
        os.makedirs(folder, exist_ok=True)
        for f in chosen:
            to_photo = np.array(data[f]["to_photo"], float)
            corners = bl.apply(to_photo, bl.corner_points_mm())[0].tolist()
            darts = bl.apply(to_photo, np.array(data[f]["tips"], float))[0].tolist()
            shutil.copy(os.path.join(photos, f), os.path.join(folder, f))
            json.dump({"corners": corners, "darts": darts, "reviewed": True},
                      open(os.path.join(folder, os.path.splitext(f)[0] + ".labels.json"), "w"))
        print(part, len(chosen), "photos")


if __name__ == "__main__":
    main()
