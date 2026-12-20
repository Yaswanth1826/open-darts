"""Exports a trained SectionNet checkpoint as sectionnet.tflite for the app.

    python export_sections.py ..\\models\\sectionnet2\\section_best.pt --out ..\\models\\sectionnet.tflite

The exported network takes [1, S, S, 6] (before then after board, flattened, RGB 0..1) and gives [1, S/2, S/2, 31] logits, the
layout of section_model.py with the channels last (what onnx2tf makes of it).
"""
import argparse
import os
import sys

import numpy as np
import torch

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "yolox_darts"))
from export_tflite import to_tflite  # noqa: E402
from section_model import SectionNet, load_weights  # noqa: E402


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("ckpt")
    parser.add_argument("--out", default="sectionnet.tflite")
    parser.add_argument("--work", default="export_sections_work")
    args = parser.parse_args()

    state = torch.load(args.ckpt, map_location="cpu")
    size = state.get("size", 384)
    net = SectionNet()
    load_weights(net, state["model"])
    net.eval()
    os.makedirs(args.work, exist_ok=True)
    onnx_path = os.path.join(args.work, "sectionnet.onnx")
    sample = torch.rand(1, 6, size, size)
    torch.onnx.export(net, sample, onnx_path, input_names=["images"], output_names=["output"], opset_version=13, dynamo=False)
    import onnx
    from onnxsim import simplify
    simplified, valid = simplify(onnx.load(onnx_path))
    assert valid, "the simplified ONNX model does not match the original"
    onnx.save(simplified, onnx_path)

    to_tflite(onnx_path, os.path.join(args.work, "tf"), args.out)

    from ai_edge_litert.interpreter import Interpreter
    with torch.no_grad():
        expected = net(sample).numpy()  # [1, 31, S/2, S/2]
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
    print("wrote", args.out, "-", round(os.path.getsize(args.out) / 1e6, 1), "MB, input size", size)


if __name__ == "__main__":
    main()
