"""Exports a YOLOX checkpoint as a fully int8 TFLite model (int8 input and output) for the phone's AI chip (NNAPI/APU).

    python export_int8.py --exp exp_darts.py --ckpt best_ckpt.pth --calib ../../my_photos_101226/images --out dartnet_apu.tflite

Differences from export_tflite.py: the box coordinates are divided by the picture size, so the one output tensor holds only values
in 0..1 (pixel coordinates next to scores would give the scores a useless int8 step), and the quantisation is calibrated on real
flattened board pictures. The app / eval_real.py must multiply the first four rows by 640 after reading the output.
"""
import argparse
import glob
import os
import shutil
import subprocess
import sys

import numpy as np
import torch

from export_tflite import Deployable, load, to_onnx


class Normalised(torch.nn.Module):
    """[1, 4 + classes, candidates] with x, y as a share of the picture (0..1) and rows 2, 3 copies of them (the app reads only the
    centre). The head's own decode (exp, scatter, broadcast) does not survive int8 quantisation, so only the cheap part is kept:
    (offset + grid cell) * stride. Scores are objectness times class score, already 0..1."""

    def __init__(self, inner, size, strides):
        super().__init__()
        self.size = float(size)
        grids, steps = [], []
        for stride in strides:
            n = int(size // stride)
            ys, xs = torch.meshgrid(torch.arange(n), torch.arange(n), indexing="ij")
            grids.append(torch.stack((xs.reshape(-1), ys.reshape(-1)), dim=0).float())  # [2, n*n]
            steps.append(torch.full((1, n * n), float(stride)))
        self.register_buffer("grid", torch.cat(grids, dim=1)[None])  # [1, 2, candidates]
        self.register_buffer("stride", torch.cat(steps, dim=1)[None])  # [1, 1, candidates]
        self.inner = inner

    def forward(self, rgb):  # [1, 3, H, W], 0..255 as the camera gives it (the int8 input is then simply pixel - 128)
        bgr = torch.cat([rgb[:, 2:3], rgb[:, 1:2], rgb[:, 0:1]], dim=1)  # YOLOX wants BGR 0..255
        raw = self.inner(bgr)  # [1, candidates, 5 + classes], x and y as offsets in cells
        scores = raw[..., 4:5] * raw[..., 5:]
        xy = (raw[..., :2].permute(0, 2, 1) / 8.0).clamp(-0.5, 0.5)  # cell offsets, small so int8 keeps them fine; the reader adds grid and stride
        return torch.cat([xy, xy, scores.permute(0, 2, 1)], dim=1)


def calibration(folder, size, count, path):
    import cv2

    files = sorted(glob.glob(os.path.join(folder, "*.jpg")) + glob.glob(os.path.join(folder, "*.png")))
    step = max(1, len(files) // count)
    pictures = []
    for f in files[::step][:count]:
        img = cv2.imread(f)
        img = cv2.resize(img, (size, size))
        pictures.append(cv2.cvtColor(img, cv2.COLOR_BGR2RGB).astype(np.float32))  # 0..255, as the model takes it
    np.save(path, np.stack(pictures))
    print("calibration pictures:", len(pictures), flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--exp", required=True)
    parser.add_argument("--ckpt", required=True)
    parser.add_argument("--calib", required=True, help="folder of flattened board pictures (images/ of a my_photos folder)")
    parser.add_argument("--out", default="dartnet_apu.tflite")
    parser.add_argument("--work", default="export_int8_work")
    parser.add_argument("--count", type=int, default=100)
    args = parser.parse_args()

    exp, wrapper = load(args.exp, args.ckpt)
    wrapper.net.head.decode_in_inference = False
    size = exp.test_size[0]
    shutil.rmtree(args.work, ignore_errors=True)
    os.makedirs(args.work)
    onnx_path = os.path.join(args.work, "dartnet.onnx")
    to_onnx(Normalised(wrapper.net, size, wrapper.net.head.strides).eval(), exp.test_size, onnx_path)
    npy = os.path.join(args.work, "calib.npy")
    calibration(args.calib, size, args.count, npy)
    np.save(os.path.join(args.work, "calibration_image_sample_data_20x128x128x3_float32.npy"), np.random.rand(20, 128, 128, 3).astype(np.float32))
    command = [sys.executable, "-m", "onnx2tf", "-i", os.path.abspath(onnx_path), "-o", "saved_model", "-n"]
    print("$", " ".join(command), flush=True)
    subprocess.run(command, check=True, cwd=args.work)
    command = [sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "quantise_saved_model.py"),
               os.path.join(args.work, "saved_model"), os.path.abspath(npy), os.path.abspath(args.out)]
    print("$", " ".join(command), flush=True)
    subprocess.run(command, check=True)
    print("wrote", args.out, "-", round(os.path.getsize(args.out) / 1e6, 1), "MB")


if __name__ == "__main__":
    main()
