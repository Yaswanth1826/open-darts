"""Exports the trained YOLOX checkpoint as DartNet.mlpackage (Core ML, FP16) for the iOS app.

    python export_coreml.py --exp exp_darts.py --ckpt best_ckpt_101226.pth --out DartNet.mlpackage

Same contract as dartnet.tflite: the input is a 640x640 RGB picture and the output is [1, 4 + classes, candidates]
(centre x, centre y, width, height in pixels, then one score per class). The input is declared as an image with scale
1/255, so Swift hands over a plain 8-bit pixel buffer and the network sees 0..1 like the Android model does. FP16
weights let Core ML run it on the Neural Engine and GPU. Needs coremltools (pip install coremltools); converting works
on Windows, but running and timing the package needs a Mac (--check does that automatically there).
"""
import argparse
import os

import numpy as np
import torch

from export_tflite import load


class CoreMLDeployable(torch.nn.Module):
    """Same output as export_tflite.Deployable, but YOLOX's head decodes with in-place slice assignments, which Core ML
    cannot convert; this decodes the raw head output with plain tensor maths instead."""

    def __init__(self, net, size):
        super().__init__()
        self.net = net
        self.net.head.decode_in_inference = False
        grids, strides = [], []
        for stride in net.head.strides:
            h, w = size[0] // stride, size[1] // stride
            ys, xs = torch.meshgrid(torch.arange(h), torch.arange(w), indexing="ij")
            grids.append(torch.stack((xs, ys), 2).reshape(-1, 2).float())
            strides.append(torch.full((h * w, 1), float(stride)))
        self.register_buffer("grid", torch.cat(grids)[None])
        self.register_buffer("stride", torch.cat(strides)[None])

    def forward(self, rgb):
        bgr = torch.cat([rgb[:, 2:3], rgb[:, 1:2], rgb[:, 0:1]], dim=1) * 255.0
        out = self.net.net(bgr) if hasattr(self.net, "net") else self.net(bgr)  # [1, candidates, 5 + classes]
        xy = (out[..., :2] + self.grid) * self.stride
        wh = torch.exp(out[..., 2:4]) * self.stride
        scores = out[..., 4:5] * out[..., 5:]
        return torch.cat([xy, wh, scores], dim=-1).permute(0, 2, 1)


def convert(wrapper, size, out, fp32=False):
    import coremltools as ct

    dummy = torch.rand(1, 3, size[0], size[1])
    traced = torch.jit.trace(wrapper, dummy)
    model = ct.convert(
        traced,
        inputs=[ct.ImageType(name="images", shape=dummy.shape, scale=1 / 255.0, color_layout=ct.colorlayout.RGB)],
        outputs=[ct.TensorType(name="output")],
        convert_to="mlprogram",
        compute_precision=ct.precision.FLOAT32 if fp32 else ct.precision.FLOAT16,
        compute_units=ct.ComputeUnit.ALL,
        minimum_deployment_target=ct.target.iOS16,
    )
    model.short_description = "Open Darts board and dart detector (YOLOX-tiny)"
    model.save(out)
    return model, dummy


def check(model, reference, dummy):
    """Compares Core ML with PyTorch on one picture. Only possible on macOS, where Core ML can run."""
    from PIL import Image

    picture = (dummy[0].permute(1, 2, 0).numpy() * 255).astype(np.uint8)
    reference.net.head.decode_in_inference = True  # the wrapper switched it off
    expected = reference(torch.from_numpy(picture.astype(np.float32) / 255.0).permute(2, 0, 1)[None])[0].detach().numpy()
    got = list(model.predict({"images": Image.fromarray(picture)}).values())[0][0]
    worst = float(np.abs(got - expected).max())
    print("output", tuple(got.shape), "| largest difference to PyTorch:", worst)
    assert worst < 2.0, "the Core ML model does not match the PyTorch model"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--exp", required=True)
    parser.add_argument("--ckpt", required=True)
    parser.add_argument("--out", default="DartNet.mlpackage")
    parser.add_argument("--fp32", action="store_true", help="keep FP32 weights (twice the size, CPU/GPU only)")
    parser.add_argument("--check", action="store_true", help="compare with PyTorch (macOS only)")
    args = parser.parse_args()

    exp, reference = load(args.exp, args.ckpt)
    wrapper = CoreMLDeployable(reference.net, exp.test_size).eval()
    model, dummy = convert(wrapper, exp.test_size, args.out, args.fp32)
    if args.check:
        check(model, reference, dummy)
    size = sum(os.path.getsize(os.path.join(d, f)) for d, _, fs in os.walk(args.out) for f in fs)
    print("wrote", args.out, "-", round(size / 1e6, 1), "MB")


if __name__ == "__main__":
    main()
