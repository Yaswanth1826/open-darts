"""Export one local ShaftNet checkpoint to a batch-one Android TFLite crop or full-board model."""
import argparse
from pathlib import Path

import numpy as np
import tensorflow as tf
import torch

from shaft_detect import load_net


def export(model, size=160):
    def layer(x, block):
        conv = block[0] if isinstance(block, torch.nn.Sequential) else block
        if isinstance(block, torch.nn.Sequential):
            conv = torch.nn.utils.fusion.fuse_conv_bn_eval(conv, block[1])
        pad = conv.padding[0]
        if pad:
            x = tf.pad(x, [[0, 0], [pad, pad], [pad, pad], [0, 0]])
        weights = conv.weight.detach().numpy().transpose(2, 3, 1, 0)
        x = tf.nn.conv2d(x, weights, strides=conv.stride[0], padding="VALID")
        x = tf.nn.bias_add(x, conv.bias.detach().numpy())
        return tf.nn.relu(x) if isinstance(block, torch.nn.Sequential) else x

    @tf.function(input_signature=[tf.TensorSpec([1, size, size, 2], tf.float32)])
    def predict(pair):
        delta = pair[..., 1:] - pair[..., :1]
        local = tf.concat([pair[..., 1:], delta, tf.abs(delta)], 3)
        for block in model.local:
            local = layer(local, block)
        context = local
        for block in model.context:
            context = layer(context, block)
        context = tf.image.resize(context, [size // 4, size // 4], method="nearest")
        return layer(layer(tf.concat([local, context], 3), model.head[0]), model.head[1])

    converter = tf.lite.TFLiteConverter.from_concrete_functions([predict.get_concrete_function()])
    return converter.convert()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--size", type=int, choices=(160, 640), default=160)
    args = parser.parse_args()
    torch.set_num_threads(2)
    net = load_net(args.checkpoint)
    buf = export(net, args.size)
    it = tf.lite.Interpreter(model_content=buf)
    it.allocate_tensors()
    rng = np.random.default_rng(42)
    for i in range(5):
        x = rng.random((1, args.size, args.size, 2), dtype=np.float32)
        if i == 0:
            x[..., 1] = x[..., 0]
        with torch.no_grad():
            expected = net(torch.from_numpy(x).permute(0, 3, 1, 2)).permute(0, 2, 3, 1).numpy()
        it.set_tensor(it.get_input_details()[0]["index"], x)
        it.invoke()
        actual = it.get_tensor(it.get_output_details()[0]["index"])
        print("max absolute difference", np.abs(expected - actual).max())
        np.testing.assert_allclose(actual, expected, atol=.0005, rtol=.0001)
    args.output.write_bytes(buf)
