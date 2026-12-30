"""Cache Personal outputs and canonical luma pairs for the Kotlin Auto 5 replay."""
import argparse
import json
from pathlib import Path
import zipfile

import cv2
import numpy as np

from eval_contact_mask import obscure_contact
from eval_shaft_fusion import opposite
from replay_auto3 import ASSETS, SCALE, load_net, predict, tips
from shaft_depth import insert_deeper
from train_shaft import shaft_direction


def grey(rgb):
    return ((rgb.astype(np.int32) @ [299, 587, 114] + 500) // 1000).astype(np.uint8)


def prepare(data, archive, out, mask_only=None, model=ASSETS / "dartnet_personal.tflite"):
    net = load_net(model)
    out.mkdir(exist_ok=False)
    cv2.setNumThreads(1)
    with zipfile.ZipFile(archive) as source, (out / "pairs.jsonl").open("w") as log:
        def read(name):
            buf = np.frombuffer(source.read(name), np.uint8)
            return cv2.cvtColor(cv2.imdecode(buf, cv2.IMREAD_COLOR), cv2.COLOR_BGR2RGB)

        for split in ("val", "test"):
            for i, record in enumerate(json.loads((data / f"{split}.json").read_text())):
                if mask_only and not record["target"]:
                    continue
                a, b = read(record["before"]), read(record["after"])
                mirror = split == "test" and opposite(source, record["after"])
                target = record["target"]
                before = grey(a)
                variants = {"original": b}
                if target:
                    xy = (np.array(target) - 320) / SCALE
                    if mask_only:
                        variants = {f"mask{mask_only}": obscure_contact(a, b, xy, mask_only)}
                    else:
                        variants["masked"] = obscure_contact(a, b, xy, 10)
                        pair = (before, grey(b))
                        axis = shaft_direction(pair, np.asarray(target))
                        variants["deeper"] = insert_deeper((a, b), target, axis, 10, grey=pair)
                for variant, rgb in variants.items():
                    view = rgb[:, ::-1] if mirror else rgb
                    raw = predict(net, view)
                    marks = tips(raw)
                    key = f"{split}-{i}-{variant}"
                    np.savez(out / key, before=before, after=grey(rgb), raw=raw)
                    print(json.dumps(dict(key=key, split=split, index=i, kind=record["kind"], variant=variant,
                                          mirror=mirror, old=record["old"], target=target, marks=marks)),
                          file=log, flush=True)
                if i % 50 == 0:
                    print(split, i, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("data", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--archive", type=Path, default=Path("training/my_photos_all.zip"))
    parser.add_argument("--model", type=Path, default=ASSETS / "dartnet_personal.tflite",
                        help="Personal TFLite asset to replay with the normalized RGB input")
    parser.add_argument("--mask-only", type=int, help="only generate positive cases at this masking radius in pixels")
    args = parser.parse_args()
    if args.mask_only is not None and args.mask_only <= 0:
        parser.error("--mask-only needs a positive pixel radius")
    prepare(args.data, args.archive, args.out, args.mask_only, args.model)
