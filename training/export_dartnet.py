"""Exports a trained DartNet checkpoint as dartnet_joint.tflite: one network for the board AND the dart tips.

    python export_dartnet.py ..\\models\\dartnet_v1\\dart_best.pt --out ..\\models\\dartnet_joint_v1.tflite [--size 512]

Takes [1, S, S, 3] (RGB 0..1, letterboxed) and gives [1, S/4, S/4, 6]:
    0, 1  board position of the cell in units of 100 mm (x right, y down, bull at 0,0)
    2     on-board margin (above 0 = on the board)
    3     tip heat (already a probability, 0..1)
    4, 5  tip offset in cells (dx, dy), read at the heat peak
The first three channels are exactly what export_boardnet.py gives, so the app's BoardCalibrator reads them unchanged.
"""
import argparse
import os
import sys

import numpy as np
import torch
import torch.nn as nn

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "yolox_darts"))
from export_tflite import to_tflite  # noqa: E402
import board_model as bm  # noqa: E402
import dart_model as dm  # noqa: E402


class Slim(nn.Module):
    def __init__(self, net):
        super().__init__()
        self.net = net

    def forward(self, x):
        out = self.net(x)
        cls = out[:, bm.CLS_SLICE]
        margin = cls[:, 1:].max(1, keepdim=True)[0] - cls[:, :1]
        return torch.cat([out[:, bm.MM_SLICE], margin, torch.sigmoid(out[:, dm.TIP:dm.TIP + 1]), out[:, dm.OFF]], 1)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ckpt")
    parser.add_argument("--out", default="dartnet_joint.tflite")
    parser.add_argument("--work", default="export_dartnet_work")
    parser.add_argument("--size", type=int, default=512)
    args = parser.parse_args()

    state = torch.load(args.ckpt, map_location="cpu")
    net = dm.DartNet()
    net.load_state_dict(state["model"] if "model" in state else state)
    net.eval()
    slim = Slim(net).eval()
    os.makedirs(args.work, exist_ok=True)
    onnx_path = os.path.join(args.work, "dartnet.onnx")
    sample = torch.rand(1, 3, args.size, args.size)
    torch.onnx.export(slim, sample, onnx_path, input_names=["images"], output_names=["output"], opset_version=13, dynamo=False)
    import onnx
    from onnxsim import simplify
    simplified, valid = simplify(onnx.load(onnx_path))
    assert valid, "the simplified ONNX model does not match the original"
    onnx.save(simplified, onnx_path)

    to_tflite(onnx_path, os.path.join(args.work, "tf"), args.out)

    from ai_edge_litert.interpreter import Interpreter
    with torch.no_grad():
        expected = slim(sample).numpy()
    interpreter = Interpreter(model_path=args.out)
    interpreter.allocate_tensors()
    detail = interpreter.get_input_details()[0]
    print("input", detail["shape"], "output", interpreter.get_output_details()[0]["shape"])
    interpreter.set_tensor(detail["index"], sample.numpy().transpose(0, 2, 3, 1).astype(np.float32))
    interpreter.invoke()
    got = interpreter.get_tensor(interpreter.get_output_details()[0]["index"]).transpose(0, 3, 1, 2)
    worst = float(np.abs(got - expected).max())
    print("largest difference to the PyTorch model:", worst)
    assert worst < 0.05, "the TFLite model does not match the PyTorch model"
    print("wrote", args.out, "-", round(os.path.getsize(args.out) / 1e6, 1), "MB, input size", args.size)


if __name__ == "__main__":
    main()
