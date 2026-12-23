"""Exports the whole-board section model as boardsections.tflite: [1,384,384,3] RGB 0..1 of the flattened board -> [1,82,2] = presence logit, dart count per section.

    python export_board_sections.py ..\\models\\bsec\\best.pt --out ..\\models\\boardsections.tflite --work <tmpdir>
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
from train_board_sections import BoardSections, set_res  # noqa: E402


class Head(torch.nn.Module):
    def __init__(self, inner):
        super().__init__()
        self.inner = inner

    def forward(self, x):
        presence, count, _ = self.inner(x)
        return torch.stack([presence, count], 2)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ckpt")
    parser.add_argument("--out", default="boardsections.tflite")
    parser.add_argument("--work", default="export_bsec_work")
    parser.add_argument("--res", type=int, default=384, help="input size the checkpoint was trained at")
    args = parser.parse_args()
    set_res(args.res)
    RES = args.res
    inner = BoardSections()
    inner.load_state_dict(torch.load(args.ckpt, map_location="cpu"))
    net = Head(inner).eval()
    os.makedirs(args.work, exist_ok=True)
    onnx_path = os.path.join(args.work, "boardsections.onnx")
    sample = torch.rand(1, 3, RES, RES)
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
