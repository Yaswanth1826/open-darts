"""Remove a runtime RGB reversal from an exported float YOLOX Focus stem.

Move BGR ordering into the first convolution's input weights. The caller still
supplies normalized RGB. Only the exact Split/Concat/Focus pattern is eligible.
Always write a separate model. The checkpoint and original export stay intact.
"""
import argparse
import hashlib
from pathlib import Path

import flatbuffers
import numpy as np
from ai_edge_litert import schema_py_generated as schema

OP = schema.BuiltinOperator


def require(ok, message):
    if not ok:
        raise ValueError(message)


def rgb_kernel(weights):
    """OHWI. Each of the four spatial offsets contributes one B,G,R triple."""
    require(weights.ndim == 4 and weights.shape[-1] == 12, "Expected four channel triples")
    return weights.reshape(*weights.shape[:-1], 4, 3)[..., ::-1].copy().reshape(weights.shape)


def fold_rgb(data):
    require(data[4:8] == b"TFL3", "Expected a TFLite FlatBuffer")
    model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(data, 0))
    require(len(model.subgraphs) == 1, "Expected one graph")
    graph = model.subgraphs[0]
    ops = graph.operators
    expected = [OP.SPLIT, OP.CONCATENATION, OP.MUL, OP.TRANSPOSE,
                *([OP.STRIDED_SLICE] * 4), OP.CONCATENATION, OP.TRANSPOSE, OP.CONV_2D]
    require([model.operatorCodes[op.opcodeIndex].builtinCode for op in ops[:11]] == expected,
            "Unsupported stem or model already converted")
    split, concat, scale, planar, *slices, focus, nhwc, conv = ops[:11]

    def constant(index, dtype):
        tensor = graph.tensors[index]
        require(tensor.type == (schema.TensorType.INT32 if dtype == "<i4" else schema.TensorType.FLOAT32),
                "Unexpected constant type")
        raw = model.buffers[tensor.buffer].data
        require(raw is not None, "Missing constant")
        return raw.view(dtype).reshape(tensor.shape)

    def ints(index):
        return constant(index, "<i4").ravel().tolist()

    def single(op):
        require(len(op.outputs) == 1, "Unexpected output count")
        return op.outputs[0]

    src, = graph.inputs
    image = graph.tensors[src]
    require(list(image.shape) == [1, 640, 640, 3] and image.type == schema.TensorType.FLOAT32,
            "Expected normalized RGB model")
    require(split.inputs[1] == src and ints(split.inputs[0]) in ([3], [-1]) and
            split.builtinOptions.numSplits == 3 and len(split.outputs) == 3 and
            list(concat.inputs) == list(reversed(split.outputs)) and concat.builtinOptions.axis in (3, -1),
            "No RGB to BGR reversal")
    require(scale.inputs[0] == single(concat) and constant(scale.inputs[1], "<f4").tolist() == [255.] and
            planar.inputs[0] == single(scale) and ints(planar.inputs[1]) == [0, 3, 1, 2],
            "Unexpected scaling or layout")
    for op in slices:
        start = ints(op.inputs[1])
        require(op.inputs[0] == single(planar) and start[:2] == [0, 0] and
                ints(op.inputs[2]) == [1, 3, 640, 640] and ints(op.inputs[3]) == [1, 1, 2, 2] and
                not any(vars(op.builtinOptions).values()), "Focus must preserve all channels")
    require(sorted(focus.inputs) == sorted(single(op) for op in slices) and
            focus.builtinOptions.axis == 1 and nhwc.inputs[0] == single(focus) and
            ints(nhwc.inputs[1]) == [0, 2, 3, 1] and conv.inputs[0] == single(nhwc),
            "Unexpected Focus concatenation")
    # Refuse branched stems or shared filters. A change there could affect another head.
    intermediate = {k for op in ops[:10] for k in op.outputs}
    kernel = graph.tensors[conv.inputs[1]]
    require(not intermediate.intersection(graph.outputs) and
            all(not intermediate.intersection(op.inputs) for op in ops[11:]) and
            sum(t.buffer == kernel.buffer for t in graph.tensors) == 1 and
            sum(list(op.inputs).count(conv.inputs[1]) for op in ops) == 1,
            "Shared stem tensors or weights")
    weights = constant(conv.inputs[1], "<f4")
    model.buffers[kernel.buffer].data = rgb_kernel(weights).view(np.uint8).ravel()
    scale.inputs = np.array([src, scale.inputs[1]], dtype=np.int32)
    graph.operators = ops[2:]
    builder = flatbuffers.Builder(len(data))
    builder.Finish(model.Pack(builder), file_identifier=b"TFL3")
    return bytes(builder.Output())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    require(args.original.resolve() != args.output.resolve(), "Use a separate output")
    original = args.original.read_bytes()
    converted = fold_rgb(original)
    if args.output.exists():
        require(args.output.read_bytes() == converted, "Refusing to overwrite a different model")
    else:
        with args.output.open("xb") as f:
            f.write(converted)
    print("Original SHA256", hashlib.sha256(original).hexdigest())
    print("RGB stem SHA256", hashlib.sha256(converted).hexdigest())


if __name__ == "__main__":
    main()
