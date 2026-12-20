"""Packs the section-model training data for Kaggle: train.jsonl, val.jsonl and every photo they use, with forward-slash paths.

    python training\\pack_pairs.py models\\pairs models\\pairs.zip

The manifests keep the photos' paths relative to the repository root (Screenshots/...), so the zip holds them at the same
paths and train_sections.py is run with --root set to the folder the zip is unpacked into.
"""
import json
import os
import sys
import zipfile

folder, target = sys.argv[1], sys.argv[2]


def used(folder):
    photos = set()
    for split in ("train", "val"):
        for line in open(os.path.join(folder, split + ".jsonl")):
            s = json.loads(line)
            photos.update((s["after"]["photo"], s["before"]["photo"]))
    return photos


photos = used(folder)
if len(sys.argv) > 3:  # a folder of manifests already uploaded: pack only the photos it does not have (an "extra" dataset)
    photos -= used(sys.argv[3])

with zipfile.ZipFile(target, "w", zipfile.ZIP_STORED) as z:
    for split in ("train", "val"):
        z.write(os.path.join(folder, split + ".jsonl"), split + ".jsonl")
    for photo in sorted(photos):
        z.write(photo, photo.replace(os.sep, "/").replace("\\", "/"))
print(target, len(photos), "photos,", round(os.path.getsize(target) / 1e6), "MB")
