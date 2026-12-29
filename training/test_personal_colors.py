from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import numpy as np
from check_personal_colors import measure_pairs, selection
from from_captures import flat_corners


class PairedCheckTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.index = self.root / "photos.jsonl"
        self.row = dict(path=str(self.root / "photo.jpg"), split="reserve", state="reviewed",
                        source="game", pixels="1", corners=flat_corners().tolist(), darts=[[400, 320]])
        self.index.write_text(json.dumps(self.row))
        (self.root / "auto5-123.png").touch()
        self.meta = dict(time=123, timing="look video=42", fresh=True, mirrored=True,
                         flatToFrame=[-1, 0, 640, 0, 1, 0, 0, 0, 1], marks=[])
        self.output = self.root / "pairs.jsonl"
        self.viewer = self.root / "review.html"

    def run_pair(self, timing):
        raw = np.zeros((8400, 9), dtype=np.float32)
        new = raw.copy()
        new[0, :5] = [240, 320, 3, 3, .9]
        with patch("check_personal_colors.load_meta", return_value={"timing": timing}), \
                patch("check_personal_colors.load_net"), \
                patch("check_personal_colors.read_probe", return_value=(None, self.meta, raw, None)), \
                patch("check_personal_colors.predict", return_value=new), redirect_stdout(io.StringIO()):
            measure_pairs(self.index, self.root, Path("model"), self.output, self.viewer)

    def test_reflection_is_applied_once_and_manual_overlay_maps_back(self):
        self.run_pair("look video=42")
        result = json.loads(self.output.read_text())
        self.assertEqual([], result["phone"])
        np.testing.assert_allclose(result["truth"], result["RGB"], atol=.001)
        html = self.viewer.read_text(encoding="utf-8")
        data = json.loads(html.split("const data=")[1].split(";")[0])
        np.testing.assert_allclose(data[0]["manual"][0][:2], [240, 320], atol=.001)

    def test_different_frame_or_duplicate_cannot_supply_truth(self):
        with self.assertRaises(ValueError):
            self.run_pair("look video=41")
        self.index.write_text((json.dumps(self.row) + "\n") * 2)
        with self.assertRaises(ValueError):
            self.run_pair("look video=42")

    def test_sample_only_includes_reviewed_reserve(self):
        rows = [self.row, dict(self.row, split="train"), dict(self.row, state="duplicate")]
        self.index.write_text("\n".join(map(json.dumps, rows)))
        self.assertEqual([self.row], list(selection(self.index, "reserve", 5)))


if __name__ == "__main__":
    unittest.main()
