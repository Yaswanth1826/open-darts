"""Synthetic tests for the temporal contact experiment. No archive required."""
import unittest

import cv2
import numpy as np
import torch

from eval_shaft import mm, metrics, trials
from shaft_data import CROP, pixel
from shaft_detect import decode
from shaft_model import ShaftNet, grid, objective, NEAR, REACH
from train_shaft import shaft_direction, augment


class ShaftTests(unittest.TestCase):
    def test_ray(self):
        pair = np.zeros((2, CROP, CROP), np.uint8)
        np.testing.assert_array_equal(shaft_direction(pair, (71, 72)), [0, 0])
        cv2.line(pair[1], (85, 72), (121, 72), 220, 6)
        np.testing.assert_allclose(shaft_direction(pair, (71, 72)), [1, 0], atol=.15)
        copy = pair.copy()
        for i in range(10):
            im, xy, visible, direction = augment(pair, (71, 72), np.random.default_rng(i))
            self.assertTrue(visible)
            self.assertEqual(im.shape, (2, 96, 96))
            self.assertAlmostEqual(np.linalg.norm(direction), 1., places=4)
            self.assertTrue(((xy >= 0) & (xy < 96)).all())
        np.testing.assert_array_equal(copy, pair)

    def test_contact_votes_use_absolute_pixels_and_do_not_average_clusters(self):
        out = torch.zeros(6, 24, 24)
        self.assertIsNone(decode(out.numpy()))
        true = torch.tensor([42., 28.])
        offsets = true[:, None, None] - grid(out[None])
        out[0, 6:8, 9:12] = 8
        out[1:3] = offsets / NEAR
        out[3, 6:8, 13:18] = 7
        out[4:6] = offsets / REACH
        out[0, 20, 20] = 10
        out[1:3, 20, 20] = 0
        hit = decode(out.numpy())
        np.testing.assert_allclose(hit["xy"], true.numpy(), atol=.01)
        self.assertGreater(hit["shaft"], 0)
        out[0] = 0
        self.assertIsNone(decode(out.numpy(), 0.))
        np.testing.assert_allclose(decode(out.numpy())["xy"], true.numpy(), atol=.01)

    def test_board_and_scoring(self):
        p = pixel((0, -100))
        np.testing.assert_allclose(mm(p), [0, -100])
        pair = np.zeros((2, 2, 640, 640), np.uint8)
        pair[0, 1] = 160
        cases = list(trials(pair, [{"target": p}, {"target": None}], (0, 10)))
        self.assertEqual(len(cases), 3)
        self.assertEqual(cases[1][3][1, round(p[1]), 320], 0)
        self.assertEqual(pair[0, 1, round(p[1]), 320], 160)
        hit = dict(support=4., xy=p)
        totals = metrics([dict(point=p, radius=0, combined=hit),
                          dict(point=None, radius=0, combined=hit)], "combined", 3)
        self.assertEqual(totals["false"], 1)
        self.assertEqual(totals["results"][0]["correct"], 1)

    def test_finite_loss_on_removals_only(self):
        torch.set_num_threads(2)
        out = ShaftNet()(torch.rand(2, 2, 96, 96))
        loss = objective(out, torch.zeros(2, 2), torch.zeros(2, dtype=torch.bool), torch.zeros(2, 2))
        loss.backward()
        self.assertTrue(torch.isfinite(loss))


if __name__ == "__main__":
    unittest.main()
