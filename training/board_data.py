"""Dataset for BoardNet: reviewed photos with four corners, labelled on the fly by board_labels.

The first call scans the .labels.json files (slow on this disk) and caches the list in models/board_manifest.json.
Train photos come from Screenshots/Training, validation photos from Screenshots/Holdout (never trained on).
"""
import json
import os
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np
import torch
from torch.utils.data import Dataset

import board_labels as bl

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
CACHE = os.path.join(ROOT, "models", "board_manifest.json")


def _read(path):
    try:
        with open(path, encoding="utf-8") as f:
            lab = json.load(f)
    except (OSError, ValueError):
        return None
    jpg = path[:-len(".labels.json")] + ".jpg"
    if lab.get("reviewed") and not lab.get("skip") and len(lab.get("corners") or []) == 4 and os.path.exists(jpg):
        return {"photo": jpg, "corners": lab["corners"]}
    return None


def scan(folder, workers=16):
    names = [os.path.join(folder, n) for n in os.listdir(folder) if n.endswith(".labels.json")]
    with ThreadPoolExecutor(workers) as pool:
        return [e for e in pool.map(_read, names) if e]


def manifest(rebuild=False):
    """{'train': [...], 'val': [...]} of {'photo', 'corners'}; cached.

    With the environment variable BOARD_PACK set to a folder made by pack_board_photos.py (unzipped), that pack is used and
    its relative photo paths are resolved against the folder, so the same code runs on a cloud machine."""
    pack = os.environ.get("BOARD_PACK")
    if pack:
        with open(os.path.join(pack, "manifest.json"), encoding="utf-8") as f:
            data = json.load(f)
        return {k: [{"photo": os.path.join(pack, e["photo"]), "corners": e["corners"]} for e in v] for k, v in data.items()}
    if os.path.exists(CACHE) and not rebuild:
        with open(CACHE, encoding="utf-8") as f:
            return json.load(f)
    data = {"train": scan(os.path.join(ROOT, "Screenshots", "Training")), "val": scan(os.path.join(ROOT, "Screenshots", "Holdout"))}
    os.makedirs(os.path.dirname(CACHE), exist_ok=True)
    with open(CACHE, "w", encoding="utf-8") as f:
        json.dump(data, f)
    return data


def manifest_v2(pack2=None):
    """v1 plus the oblique sessions of pack_board_new.py: {'train', 'val', 'new_train', 'new_val'}.

    manifest2.json is looked for in BOARD_PACK (cloud) or in `pack2` / models/pack2 (the unzipped board_pack2.zip)."""
    m = manifest()
    folder = os.environ.get("BOARD_PACK") or pack2 or os.path.join(ROOT, "models", "pack2")
    with open(os.path.join(folder, "manifest2.json"), encoding="utf-8") as f:
        extra = json.load(f)
    for k, v in extra.items():
        m[k] = [{"photo": os.path.join(folder, e["photo"]), "corners": e["corners"]} for e in v]
    return m


class BoardData(Dataset):
    def __init__(self, items, size=512, train=True, strength=1.0, seed=0, limit=None, occlude=0.0):
        self.items = items[:limit] if limit else items
        self.size, self.train, self.strength, self.seed, self.occlude = size, train, strength, seed, occlude

    def __len__(self):
        return len(self.items)

    def __getitem__(self, i):
        item = self.items[i]
        photo = cv2.imread(item["photo"], cv2.IMREAD_COLOR)
        corners = np.float32(item["corners"])
        rng = np.random.default_rng((self.seed, i, int.from_bytes(os.urandom(4), "little")) if self.train else (self.seed, i))
        # validation also moves the camera, so the score shows how it copes with a camera nobody calibrated
        image, t = bl.make_sample(photo, corners, self.size, rng, self.strength, self.occlude)
        x = torch.from_numpy(cv2.cvtColor(image, cv2.COLOR_BGR2RGB)).permute(2, 0, 1).float() / 255
        return {"image": x, "mm": torch.from_numpy(t["mm"]), "valid": torch.from_numpy(t["valid"]),
                "cls": torch.from_numpy(t["cls"]), "heat": torch.from_numpy(t["heat"]), "index": i}
