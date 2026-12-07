"""Audit photos that have not been labelled yet, using what the app saw (corners and darts in the JPEG comment) as the label.

    python audit_raw.py ../Screenshots/Training/Training031226_thin --out audit031226.json
    python label_photos.py --queue audit031226.json

Same checks and output as audit_labels.py; photos the network agrees with the app on score 0 and can be left for last.
"""
import argparse
import json
import os
import sys

from audit_labels import Net, audit_photo
from from_captures import load_meta, photos_in


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folder")
    parser.add_argument("--model", default=os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "dartnet.tflite"))
    parser.add_argument("--out", default="audit_raw.json")
    args = parser.parse_args()
    net = Net(args.model)
    paths = list(photos_in(args.folder))
    results = []
    for n, photo in enumerate(paths):
        meta = load_meta(photo)
        if meta is None or len(meta.get("corners", [])) != 4:
            continue
        r = audit_photo(net, photo, meta)
        if "fix" in meta or "fix" in str(meta.get("note", "")):
            r["reasons"].append("player_fix"); r["score"] += 4
        results.append(r)
        if (n + 1) % 50 == 0:
            print(f"{n + 1}/{len(paths)}", file=sys.stderr, flush=True)
    results.sort(key=lambda r: -r["score"])
    json.dump(results, open(args.out, "w"), indent=1, default=float)
    flagged = [r for r in results if r["reasons"]]
    print(f"{len(results)} photos audited, {len(flagged)} flagged; written to {args.out}")
    kinds = {}
    for r in flagged:
        for reason in set(x.split(" ")[0] for x in r["reasons"]):
            kinds[reason] = kinds.get(reason, 0) + 1
    for kind, count in sorted(kinds.items(), key=lambda kv: -kv[1]):
        print(f"  {kind}: {count}")


if __name__ == "__main__":
    main()
