"""Run with python training/test_contact.py. No personal photos required."""
import unittest

import cv2
import numpy as np
import torch

from contact_pairs import ADD, REMOVE, NO_CHANGE, SIZE, transition
from contact_model import CELL_MM, ContactNet, GRID, decode, objective
from contact_motion import BoardReference
from sections import nominal_corners
from train_contact import obscure
from eval_contact_mask import obscure_contact, summarize


class ContactTests(unittest.TestCase):
    def test_arrival_and_retrieval(self):
        old = [(0., 0.), (90., 70.)]
        self.assertEqual(transition(old, [(91., 70.), (0., 1.), (10., 0.)]), (ADD, (10., 0.)))
        self.assertEqual(transition(old, old[::-1]), (NO_CHANGE, None))
        self.assertEqual(transition(old, []), (REMOVE, None))
        self.assertEqual(transition(old, old[:1]), (REMOVE, None))
        self.assertIsNone(transition([], old))
        self.assertIsNone(transition(old, [(20., 0.)]))
        self.assertIsNone(transition([(0., 0.)], [(-3., 0.), (3., 0.)]))

    def test_mask_and_decode_share_coordinates(self):
        images = np.zeros((2, SIZE, SIZE), np.uint8)
        images[1].fill(200)
        tip = np.array([3.25, -2.25]) * CELL_MM
        obscure(images, tip, 4)
        self.assertEqual(images[1, SIZE // 2 - 9, SIZE // 2 + 13], 0)
        self.assertEqual(images[1, SIZE // 2, SIZE // 2], 200)
        out = torch.zeros(2, 5, GRID, GRID)
        out[:, 0] = -12
        out[0, :3, GRID // 2 - 3, GRID // 2 + 3] = torch.tensor([20., -.25, .25])
        got, probability = decode(out)
        np.testing.assert_allclose(got[0].numpy(), tip, atol=1e-4)
        self.assertGreater(probability[0].item(), .99)
        self.assertLess(probability[1].item(), .01)

    def test_mask_study_isolates_the_new_tip_and_counts_negative_pairs_once(self):
        before = np.zeros((640, 640, 3), np.uint8)
        after = np.full_like(before, 200)
        masked = obscure_contact(before, after, (0, 0), 10)
        self.assertTrue((masked[320, 320] == 0).all())
        self.assertTrue((masked[320, 331] == 200).all())
        self.assertTrue((after == 200).all())
        old = [(0, 0)]
        rows = [((0, -60), old, 0, [(.98, 1, 0), (.7, 0, -60)]),
                ((0, -60), old, 5, [(.75, 0, 50)]),
                ((0, -60), old, 10, [(.08, 0, -60)]),
                (None, old, 0, [(.8, 2, 0)]), (None, old, 0, [(.1, 0, 50)])]
        counts, errors, false, negatives = summarize(rows, .35)
        self.assertEqual((counts[0]["correct"], counts[5]["wrong"], counts[10]["missed"]), (1, 1, 1))
        self.assertEqual(counts[5]["wrong_at_0.75_or_above"], 1)
        self.assertEqual(errors[0], [0])
        self.assertEqual((false, negatives), (0, 2))
        self.assertEqual(summarize(rows, .08)[2], 1)

    def test_training_with_no_arrivals(self):
        torch.set_num_threads(2)
        pair = torch.rand(2, 2, SIZE, SIZE)
        model = ContactNet()
        out = model(pair)
        self.assertEqual(tuple(out.shape), (2, 5, GRID, GRID))
        loss = objective(out, pair, torch.zeros(2, 2), torch.zeros(2, dtype=torch.bool))
        loss.backward()
        self.assertTrue(torch.isfinite(loss))
        self.assertTrue(all(torch.isfinite(p.grad).all() for p in model.parameters()))

    def test_flow_tracks_translation_and_rejects_lost_board(self):
        image = np.random.default_rng(42).integers(0, 256, (512, 512), dtype=np.uint8)
        image = cv2.GaussianBlur(image, (5, 5), 1)
        corners = nominal_corners(512)
        ref = BoardReference(image, corners)
        shifted = cv2.warpAffine(image, np.float32([[1, 0, 8], [0, 1, -6]]), (512, 512))
        np.testing.assert_allclose(ref.track(shifted), corners + [8, -6], atol=.5)
        self.assertIsNone(ref.track(np.zeros_like(image)))


if __name__ == "__main__":
    unittest.main()
