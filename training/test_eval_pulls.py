import io
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np
from eval_pulls import run


class ReplayTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.photos = {}
        self.worker = SimpleNamespace(stdin=io.BytesIO(), stdout=io.BytesIO(b"0 12 true 200\n" * 5))
        self.game = dict(folder=str(self.root), baseline=[], occupied=[], obscured=[])

    def photo(self, time, note, session="a", suffix="", label=None):
        path = self.root / f"20261229-120000-{time:03}{suffix}.jpg"
        path.touch()
        self.photos[path] = dict(note=note, sequenceSession=session)
        if label:
            self.game[label].append(path.name)
        return path.name

    def replay(self):
        self.game["photos"] = len(self.photos)
        with patch("eval_pulls.load_meta", self.photos.get), patch("eval_pulls.flat", return_value=np.zeros(1, np.uint8)):
            return run(self.worker, self.game, {})

    def test_simultaneous_score_is_never_the_before_image(self):
        self.photo(1, "sample", label="baseline")
        self.photo(2, "dart-SINGLE-1", suffix=" (1)")
        self.photo(2, "empty", label="occupied")
        row, = self.replay()
        self.assertIsNone(row["full"])
        self.assertNotIn("accepted", row)

    def test_session_change_discards_both_references(self):
        self.photo(1, "sample", label="baseline")
        self.photo(2, "dart-SINGLE-5")
        self.photo(3, "empty", session="b")
        row, = self.replay()
        self.assertIsNone(row["baseline"])
        self.assertIsNone(row["full"])

    def test_false_clear_is_never_the_next_reference(self):
        first = self.photo(1, "sample", label="baseline")
        self.photo(2, "dart-SINGLE-5")
        self.photo(3, "empty", label="occupied")
        second = self.photo(4, "empty")
        self.photo(5, "dart-SINGLE-5")
        self.photo(6, "empty")
        rows = self.replay()
        self.assertEqual([first, first, second], [r["baseline"] for r in rows])
        self.assertEqual(2, self.worker.stdin.getvalue().count(b"\x03"))

    def test_contradictory_labels_fail(self):
        name = self.photo(1, "empty", label="occupied")
        self.game["obscured"].append(name)
        with self.assertRaises(ValueError):
            self.replay()


if __name__ == "__main__":
    unittest.main()
