import io
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import numpy as np
from eval_pulls import run
from replay_relocation import views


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

    def test_explicit_views_can_include_partial_visits_without_becoming_labels(self):
        baseline, pair, full, later = [self.root / f"{n}.jpg" for n in range(4)]
        samples = [pair, full, later]
        self.assertEqual(list(views(baseline, full, samples=samples)), [(p, None) for p in samples])
        for invalid in [baseline, self.root / "other" / later.name]:
            with self.assertRaises(ValueError):
                list(views(baseline, full, samples=[invalid]))
        with self.assertRaises(ValueError):
            list(views(baseline, full, later, samples))

    def test_relocation_range_requires_reviewed_labels(self):
        baseline, full, after, end = [self.root / f"{n}.jpg" for n in range(4)]
        for path, reviewed in [(after, False), (end, True)]:
            path.touch()
            path.with_suffix(".labels.json").write_text(json.dumps(dict(reviewed=reviewed, darts=[])))
        with patch("replay_relocation.load_meta", return_value={"note": "sample"}):
            self.assertEqual(list(views(baseline, full, end)), [(end, 0)])


if __name__ == "__main__":
    unittest.main()
