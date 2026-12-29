from pathlib import Path
import tempfile
import unittest

from compare_probes import build, unmatched


class ProbeTest(unittest.TestCase):
    def test_strong_enough_neighbour_inside_five_pixels_matches(self):
        mark = [(0, 0, .35)]
        self.assertFalse(unmatched(mark, [(3, 4, .35)]))
        self.assertTrue(unmatched(mark, [(3, 4.1, .9)]))
        self.assertTrue(unmatched(mark, [(3, 4, .349)]))
        self.assertFalse(unmatched([(0, 0, .3)], []))

    def test_one_frame_can_differ_in_both_directions(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            png = root / "example folder" / "auto5-0.png"
            png.parent.mkdir()
            png.touch()
            report = root / "results.html"
            row = dict(path=str(png), phoneTips=[[20, 20, .5]], cpuTips=[[30, 30, .9]], time=0)
            counts = build([row, dict(row, time=1, phoneTips=[])], report)
            self.assertEqual(dict(frames=2, disagree=2, phone=1, cpu=2, emptyPhone=1), counts)
            html = report.read_text(encoding="utf-8")
            self.assertIn("example%20folder/auto5-0.png", html)
            self.assertNotIn("/*REPLAY_DATA*/", html)
            self.assertNotIn(str(root), html)


if __name__ == "__main__":
    unittest.main()
