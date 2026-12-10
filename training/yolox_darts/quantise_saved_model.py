"""Quantises the SavedModel onnx2tf wrote (export_int8.py makes it) to a fully int8 TFLite model with our own calibration pictures.

    python quantise_saved_model.py <work>/saved_model calib.npy out.tflite
"""
import sys

import numpy as np
import tensorflow as tf

saved, calib_path, out = sys.argv[1:4]
pictures = np.load(calib_path)  # [N, 640, 640, 3] float32, 0..255


def representative():
    for p in pictures:
        yield [p[None].astype(np.float32)]


converter = tf.lite.TFLiteConverter.from_saved_model(saved)
converter.optimizations = [tf.lite.Optimize.DEFAULT]
converter.representative_dataset = representative
converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
converter.inference_input_type = tf.int8
converter.inference_output_type = tf.int8
open(out, "wb").write(converter.convert())
print("wrote", out)
