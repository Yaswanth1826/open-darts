"""Screen the exact training JPEGs for possible missing labels. Never auto-correct labels."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import threading
import zipfile

import cv2
import numpy as np

from audit_v4 import side
from eval_real import apply, to_mm_matrix, MM_TO_FLAT
from replay_auto3 import load_net, predict, tips


def unexplained(truth, predictions):
    return [p for p in predictions if p[2] >= .65 and
            (not len(truth) or np.linalg.norm(np.asarray(truth) - p[:2], axis=1).min() > 13)]


def review_queue(records):
    return [dict(path=r["path"], pixels=r["pixels"], score=len(r["extra"]), manual_contacts=True,
                 reasons=["Check possible missing contact or false detection"]) for r in records if r["extra"]]


def screen(archive, index, model, workers):
    rows = {r["pixels"]: r for r in map(json.loads, (index / "reserve_checked.jsonl").read_bytes().splitlines())}
    thread = threading.local()
    cv2.setNumThreads(1)

    def run(name):
        if not hasattr(thread, "net"):
            thread.net = load_net(model)
        row = rows[Path(name).stem.split("_")[1]]
        rgb = cv2.cvtColor(cv2.imdecode(np.frombuffer(z.read(name), np.uint8), 1), cv2.COLOR_BGR2RGB)
        truth = apply(to_mm_matrix(row["corners"]), row["darts"])
        mirrored = side(row["corners"]).startswith("left_")
        detections = tips(predict(thread.net, rgb[:, ::-1] if mirrored else rgb))
        mm = [(((640-x if mirrored else x)-320)/MM_TO_FLAT, (y-320)/MM_TO_FLAT, float(score))
              for x, y, score in detections if score >= .35]
        return dict(path=row["path"], pixels=row["pixels"], note=row["note"],
                    truth=truth.tolist(), mm=mm, extra=unexplained(truth, mm))

    with zipfile.ZipFile(archive) as z, ThreadPoolExecutor(workers) as pool:
        names = [name for name in z.namelist() if name.endswith("_flat0.jpg")]
        if not names:
            raise ValueError("No rectified update photos")
        yield from pool.map(run, names)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("archive", "index", "model", "out", "queue"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--workers", type=int, default=4)
    args = parser.parse_args()
    with args.out.open("x", encoding="utf-8") as out:
        for i, record in enumerate(screen(args.archive, args.index, args.model, args.workers)):
            print(json.dumps(record), file=out, flush=True)
            if i % 250 == 0:
                print(i + 1, flush=True)
    queue = review_queue(map(json.loads, args.out.read_bytes().splitlines()))
    with args.queue.open("x", encoding="utf-8") as file:
        json.dump(queue, file, indent=2)
    print("Inspect before deciding whether to defer", len(queue), "photos")
