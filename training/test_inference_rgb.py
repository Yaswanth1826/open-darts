from pathlib import Path
import tempfile
import unittest

import numpy as np
from ai_edge_litert import schema_py_generated as schema

from audit_inference import different, residual, summary
from fold_personal_rgb import fold_rgb, rgb_kernel
from replay_auto3 import ASSETS, load_net, predict


class ColorOrderTest(unittest.TestCase):
    def test_fold_reverses_colors_inside_each_spatial_offset(self):
        rng = np.random.default_rng(42)
        image = rng.random((3, 3, 4, 3))
        weights = rng.random((24, 3, 3, 12))
        converted = rgb_kernel(weights)
        expected = weights.reshape(24, -1) @ image[..., ::-1].ravel()
        actual = converted.reshape(24, -1) @ image.ravel()
        np.testing.assert_allclose(actual, expected)
        np.testing.assert_array_equal(rgb_kernel(converted), weights)

    def test_rejects_non_focus_layout(self):
        with self.assertRaises(ValueError):
            rgb_kernel(np.zeros((24, 3, 3, 3)))
        with self.assertRaises(ValueError):
            fold_rgb(b"not a tflite model")

    def test_report_distinguishes_choice_of_channels_from_thresholds(self):
        self.assertTrue(different([(1, 2, .4)], [(1, 2, .2)]))
        ref = np.zeros((2, 9))
        other = ref.copy()
        other[:, 0] = 3
        other[:, 3] = 100000  # unused box size
        other[:, 4] = .5
        a, b = residual(ref, other), residual(ref, ref)
        row = dict(reflected=False, phone_rgb=a, phone_bgr=b, candidate_rgb=b,
                   rgb_difference=True, bgr_difference=False, rounded_difference=False,
                   candidate_difference=False, candidate_flips=0)
        data = summary([row])
        self.assertEqual(1, data["closer_to_bgr_scores"])
        self.assertEqual(1.5, data["phone_rgb_xy_median"])
        self.assertEqual(0, data["candidate_max_score"])

    @unittest.skipUnless((ASSETS / "dartnet_personal.tflite").exists(), "Private Personal asset absent")
    def test_current_model_stays_rgb_and_cannot_be_folded_twice(self):
        original = ASSETS / "dartnet_personal.tflite"
        converted = fold_rgb(original.read_bytes())
        with self.assertRaises(ValueError):
            fold_rgb(converted)
        model = schema.ModelT.InitFromObj(schema.Model.GetRootAsModel(converted, 0))
        graph = model.subgraphs[0]
        self.assertEqual(schema.BuiltinOperator.MUL, model.operatorCodes[graph.operators[0].opcodeIndex].builtinCode)
        self.assertEqual(graph.inputs[0], graph.operators[0].inputs[0])
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / "rgb.tflite"
            output.write_bytes(converted)
            rgb = np.random.default_rng(18).integers(0, 256, (640, 640, 3), dtype=np.uint8)
            old, new = load_net(original), load_net(output)
            expected = predict(old, rgb)
            actual = predict(new, rgb)
            del new  # release the Windows memory map before temporary directory cleanup
            self.assertLess(residual(expected, actual)["max_score"], .001)
            self.assertLess(residual(expected, actual)["max_xy"], .01)
            self.assertGreater(residual(expected, predict(old, rgb[..., ::-1]))["xy"], .1)


if __name__ == "__main__":
    unittest.main()
