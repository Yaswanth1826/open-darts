"""Synthetic tests for the temporal contact experiment. No archive required."""
import unittest

import cv2
import numpy as np
import torch

from eval_shaft import mm, metrics, trials, predict
from contact_motion import SwingReference, project
from eval_swing import move
from sections import nominal_corners
from shaft_data import CROP, pixel
from shaft_depth import insert_deeper
from eval_shaft_fusion import select
from shaft_detect import decode, candidate_window
from shaft_model import ShaftNet, grid, objective, NEAR, REACH
from train_shaft import shaft_direction, augment


class ShaftTests(unittest.TestCase):
    def test_deep_insertion_trims_the_point_and_keeps_other_darts(self):
        images = np.zeros((2, 96, 96), np.uint8)
        images[1, 45:52, 48:80] = 180
        images[1, 45:52, 58:80] = 240
        images[1, 5:8, 28:50] = 200
        xy = (48, 48)
        original = images.copy()
        changed = insert_deeper(images, xy, (1., 0.), 10)
        self.assertEqual(changed[48, 49], 240)
        self.assertEqual(changed[48, 45], 0)
        np.testing.assert_array_equal(changed[:10], images[1, :10])
        rgb = np.repeat(images[..., None], 3, axis=-1)
        color = insert_deeper(rgb, xy, (1., 0.), 10, grey=images)
        np.testing.assert_array_equal(color, np.repeat(changed[..., None], 3, axis=-1))
        np.testing.assert_array_equal(insert_deeper(images, xy, (0., 0.), 10), images[1])
        np.testing.assert_array_equal(images, original)

    def test_crop_grid_and_no_proposal_fallback(self):
        pair = np.zeros((2, 640, 640), np.uint8)
        pair[1, 567, 45] = 255
        full, origin = candidate_window(pair, None)
        self.assertIs(full, pair)
        np.testing.assert_array_equal(origin, [0, 0])
        crop, origin = candidate_window(pair, [45., 567.])
        self.assertEqual(crop.shape, (2, 160, 160))
        x, y = origin
        self.assertEqual(crop[1, 567-y, 45-x], 255)
        self.assertEqual((x % 8, y % 8), (0, 0))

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

    def test_temporal_change_requires_direction_and_strength(self):
        contact = dict(xy=[320, 320], axis=[1., 0.], support=14., shaft=4.)
        self.assertEqual(select([], [(.8, 8, 0)], contact)[1], [0., 0.])
        for mark in [(8, 5), (1, 0), (-8, 0), (40, 0)]:
            self.assertEqual(select([], [(.8, *mark)], contact)[1], list(mark))
        self.assertEqual(select([], [], contact)[1], [0., 0.])
        self.assertIsNone(select([], [], dict(contact, support=8.))[1])
        self.assertIsNone(select([(0, 0)], [], contact)[1])
        self.assertIsNone(select([(0, 20)] * 3, [(.8, 8, 0)], contact)[1])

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

    def test_fixed_reference_after_occlusion_and_camera_movement(self):
        image = np.random.default_rng(42).integers(0, 256, (512, 512), dtype=np.uint8)
        image = cv2.GaussianBlur(image, (5, 5), 1)
        corners = nominal_corners(512)
        tracker = SwingReference(image, corners)
        shifted, transform = move(image, 10, .12, .95)
        self.assertIsNone(tracker.track(np.zeros_like(image)))
        self.assertEqual(tracker.path, "lost")
        self.assertIsNone(tracker.track(image[:256]))
        np.testing.assert_allclose(tracker.track(shifted), project(transform, corners), atol=1.)
        np.testing.assert_allclose(tracker.track(image), corners, atol=.5)
        self.assertFalse(tracker._check(image, corners[[0, 1, 3, 2]]))
        self.assertFalse(tracker._check(np.zeros_like(image), corners))

    def test_lost_pose_is_counted_without_running_the_model(self):
        examples = trials([None], [{"target": [320, 320], "path": "lost"}], (0, 10))
        rows = predict(None, examples)
        self.assertEqual(len(rows), 2)
        for radius in (0, 10):
            self.assertEqual(metrics(rows, "combined", 3)["results"][radius]["missed"], 1)

    def test_finite_loss_on_removals_only(self):
        torch.set_num_threads(2)
        out = ShaftNet()(torch.rand(2, 2, 96, 96))
        loss = objective(out, torch.zeros(2, 2), torch.zeros(2, dtype=torch.bool), torch.zeros(2, 2))
        loss.backward()
        self.assertTrue(torch.isfinite(loss))


if __name__ == "__main__":
    unittest.main()
