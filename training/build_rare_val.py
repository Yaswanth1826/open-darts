"""A bigger validation set for the rare rings (double bull, bull, doubles, trebles).

The own Holdout has only 2 double bulls and 27 doubles, too few to see whether a model got better there. The DeepDarts
sessions that were kept out of training (build_pairs.DEEPDARTS_TEST) are real, labelled and never trained on, so their
pairs make a second validation set. Run from the repository root:

    python training\\build_rare_val.py --deepdarts models\\deepdarts --own models\\pairs_v3\\val.jsonl --out models\\pairs_v3_rare

Writes <out>\\val.jsonl (own val + public pairs that throw a rare ring; every pair with a double bull, bull or double,
a share of the trebles and singles, and some empty ones) and prints the dart counts per ring. For evaluation only:
DeepDarts has no verified licence, so the pairs must not leave this PC.
"""
import argparse
import collections
import json
import os
import random

import build_pairs


def ring_of(score):
    return "DB" if score == "DB" else "SB" if score == "SB" else score[0] if score[0] in "DT" else "miss" if score == "miss" else "S"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--deepdarts", required=True)
    parser.add_argument("--own", help="the own val.jsonl to include as it is")
    parser.add_argument("--out", required=True)
    parser.add_argument("--treble", type=int, default=250, help="trebles to keep")
    parser.add_argument("--single", type=int, default=150, help="pairs with only singles to keep")
    parser.add_argument("--seed", type=int, default=0)
    args = parser.parse_args()
    rng = random.Random(args.seed)
    pairs = build_pairs.build(build_pairs.deepdarts_frames(args.deepdarts, test_only=True), args.seed)
    rare, treble, single = [], [], []
    for s in pairs:
        rings = {ring_of(n) for n in s["new_scores"]}
        if s["kind"] == "same" or not s["new"]:
            continue
        (rare if rings & {"DB", "SB", "D"} else treble if "T" in rings else single).append(s)
    for group, keep in ((treble, args.treble), (single, args.single)):
        rng.shuffle(group)
        del group[keep:]
    chosen = rare + treble + single
    own = [json.loads(l) for l in open(args.own)] if args.own else []
    os.makedirs(args.out, exist_ok=True)
    with open(os.path.join(args.out, "val.jsonl"), "w") as f:
        for s in own + chosen:
            f.write(json.dumps(s) + "\n")
    count = collections.Counter(ring_of(n) for s in chosen for n in s["new_scores"])
    print(len(pairs), "public test pairs;", len(chosen), "kept; public darts per ring:", dict(count), "| own pairs:", len(own))


if __name__ == "__main__":
    main()
