"""Mount the original Personal dataset and the train-only update for YOLOX."""
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
import zipfile


def recovered_best(root, sha256):
    """Find the validation best recovered from the cancelled Personal v2 run."""
    matches = []
    for path, folders, files in os.walk(root):
        folders[:] = [d for d in folders if d not in ("images", "labels")]
        if "best_ckpt.pth" in files:
            matches.append(Path(path) / "best_ckpt.pth")
    if len(matches) != 1 or hashlib.sha256(matches[0].read_bytes()).hexdigest() != sha256:
        raise ValueError(f"Expected the exact Personal v2 epoch 2 best checkpoint. Found {matches}")
    return matches[0]


def locate(root, temp, marker, archive):
    matches = []
    for path, folders, files in os.walk(root):
        folders[:] = [d for d in folders if d not in ("images", "labels")]
        matches.extend(Path(path) / name for name in (marker, archive) if name in files)
    if len(matches) != 1:
        raise ValueError(f"Expected one {marker} or {archive}. Found {matches}")
    item = matches[0]
    if item.suffix == ".zip":
        dest = Path(tempfile.mkdtemp(dir=temp))
        with zipfile.ZipFile(item) as z:
            if marker not in z.namelist():
                raise ValueError(f"Missing {marker}")
            z.extractall(dest)
        item = dest / marker
    return item.parent, json.loads(item.read_bytes())


def check_split(root, split, counts):
    images = {p.stem for p in (root / "images" / split).glob("*.jpg")}
    labels = {p.stem for p in (root / "labels" / split).glob("*.txt")}
    if not images or images != labels or len(images) != sum(r["pairs"] for r in counts):
        raise ValueError(f"Unpaired or incomplete {split} data at {root}")
    sources = {re.sub(r"_(whole|flat[0-9]+|close[0-9]+)$", "", name) for name in images}
    if len(sources) != sum(r["sources"] for r in counts):
        raise ValueError(f"Missing or duplicate sources in {split}")
    return images, sources


def prepare_inputs(root, temp, sha256):
    old, base = locate(root, temp, "personal_darts.json", "my_photos_all.zip")
    new, extra = locate(root, temp, "personal_update.json", "personal_after_ab.zip")
    splits = {"TrainingV3": "train", "Training-a": "train", "Training-b": "train",
              "Holdout": "val", "Holdout2": "test"}
    if base["schema"] != "open-darts-personal-v1" or base["splits"] != splits:
        raise ValueError("Attach darts-mine-all v1")
    if extra["schema"] != "open-darts-after-ab-v1" or extra["weights"] != "personal_v1_epoch25.pth":
        raise ValueError("Attach the Personal update")
    checkpoint = new / "personal_v1_epoch25.pth"
    if extra["sha256"] != sha256 or hashlib.sha256(checkpoint.read_bytes()).hexdigest() != sha256:
        raise ValueError("The starting weights differ from Personal v1")
    seen, groups, sizes = set(), [], {}
    for split in ("train", "val", "test"):
        rows = [base["counts"][s] for s in splits if splits[s] == split]
        names, sources = check_split(old, split, rows)
        if seen & sources:
            raise ValueError("Overlapping Personal splits")
        seen.update(sources)
        sizes[split] = len(names)
        if split == "train":
            groups.append((old, names))
    names, sources = check_split(new, "train", list(extra["counts"].values()))
    if seen & sources or not all(re.fullmatch("after_[a-f0-9]{64}", name) for name in sources):
        raise ValueError("Unexpected update sources")
    groups.append((new, names))
    sizes["train"] += len(names)
    mix = Path(tempfile.mkdtemp(prefix="personal_", dir=temp))
    for folder, suffix in (("images", ".jpg"), ("labels", ".txt")):
        target = mix / folder / "train"
        target.mkdir(parents=True)
        for directory, stems in groups:
            source = directory / folder / "train"
            for name in stems:
                (target / (name + suffix)).symlink_to(source / (name + suffix))
        (mix / folder / "val").symlink_to(old / folder / "val", target_is_directory=True)
    print("Combined train pairs", sizes["train"], "validation", sizes["val"], "reserved test", sizes["test"])
    return mix, sizes, checkpoint
