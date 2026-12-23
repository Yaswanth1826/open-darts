"""Run BoardNet training on a cloud GPU machine (Lightning AI Studio, Modal, a rented box, Colab shell...).

    python training/cloud_board.py --pack /path/board_pack.zip --out /persistent/boardnet [train_board.py options]

Unzips the pack once next to the zip, points BOARD_PACK at it and starts train_board.py with --resume, so a restart of the
machine (Lightning Studios restart every 4 hours) just continues from <out>/board_last.pt. Keep --out on storage that
survives restarts. To start from the CPU run done on the PC, copy its board_last.pt into --out first.
Any further options are passed to train_board.py, e.g. --size 512 --batch 32 --epochs 30 --epoch-size 20000 --workers 8.
"""
import argparse
import os
import subprocess
import sys
import zipfile


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--pack", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--pack2", help="board_pack2.zip (oblique sessions); unzipped into the same folder, use with --manifest v2")
    a, rest = ap.parse_known_args()
    folder = os.path.splitext(a.pack)[0]
    if not os.path.exists(os.path.join(folder, "manifest.json")):
        print("unzipping", a.pack, flush=True)
        with zipfile.ZipFile(a.pack) as z:
            z.extractall(folder)
    if a.pack2 and not os.path.exists(os.path.join(folder, "manifest2.json")):
        with zipfile.ZipFile(a.pack2) as z:
            z.extractall(folder)
    here = os.path.dirname(os.path.abspath(__file__))
    env = dict(os.environ, BOARD_PACK=folder, PYTHONPATH=here)
    os.makedirs(a.out, exist_ok=True)
    cmd = [sys.executable, "-u", os.path.join(here, "train_board.py"), "--out", a.out, "--resume"] + rest
    print(" ".join(cmd), flush=True)
    sys.exit(subprocess.call(cmd, env=env))


if __name__ == "__main__":
    main()
