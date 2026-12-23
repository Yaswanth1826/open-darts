"""Exports a trained tip refiner as tiprefine.tflite: [1,96,96,3] RGB 0..1 -> [1,3] = dx, dy (mm from the window centre), tip logit.

    python export_tiprefine.py ..\\models\\tiprefine\\tip_best.pt --out ..\\models\\tiprefine.tflite --work <tmpdir>
"""
import argparse
import os
import sys

import numpy as np
import torch

here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(here, "yolox_darts"))
sys.path.insert(0, here)
from export_tflite import to_tflite  # noqa: E402
from train_tip_refine import TipRefine, WIN  # noqa: E402


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ckpt")
    parser.add_argument("--out", default="tiprefine.tflite")
    parser.add_argument("--work", default="export_tip_work")
    args = parser.parse_args()
    net = TipRefine()
    net.load_state_dict(torch.load(args.ckpt, map_location="cpu")["model"])
    net.eval()

    class RgbIn(torch.nn.Module):
        """The refiner was trained on OpenCV (BGR) crops; the app feeds RGB, so swap inside the model."""
        def __init__(self, inner):
            super().__init__()
            self.inner = inner

        def forward(self, x):
            return self.inner(x[:, [2, 1, 0]])

    net = RgbIn(net).eval()
    os.makedirs(args.work, exist_ok=True)
    onnx_path = os.path.join(args.work, "tiprefine.onnx")
    sample = torch.rand(1, 3, WIN, WIN)
    torch.onnx.export(net, sample, onnx_path, input_names=["images"], output_names=["output"], opset_version=13, dynamo=False)
    import onnx
    from onnxsim import simplify
    simplified, valid = simplify(onnx.load(onnx_path))
    assert valid
    onnx.save(simplified, onnx_path)
    to_tflite(onnx_path, os.path.join(args.work, "tf"), args.out)

    from ai_edge_litert.interpreter import Interpreter
    with torch.no_grad():
        expected = net(sample).numpy()
    it = Interpreter(model_path=args.out)
    it.allocate_tensors()
    d = it.get_input_details()[0]
    it.set_tensor(d["index"], sample.numpy().transpose(0, 2, 3, 1).astype(np.float32))
    it.invoke()
    got = it.get_tensor(it.get_output_details()[0]["index"])
    worst = float(np.abs(got - expected).max())
    print("largest difference to the PyTorch model:", worst)
    assert worst < 0.05
    print("wrote", args.out, round(os.path.getsize(args.out) / 1e6, 2), "MB")


if __name__ == "__main__":
    main()
