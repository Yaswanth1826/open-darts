"""Small synthetic fixtures for phone log accounting."""
import unittest

from audit_auto_games import summarize


class AuditGamesTests(unittest.TestCase):
    def test_exact_boundaries_and_shared_camera_frame(self):
        day = "2026-12-28 "
        lines = [day + "12:29:59 score-delivered S2 firstSeenToCallbackMs=100",
                 day + "12:30:00 confirm S3 tip=(0,0) sightings=2 fresh=2",
                 day + "12:30:00 confirm S7 tip=(1,1) sightings=2 fresh=2",
                 day + "12:30:00 scoring look 222 ms: test board reused q=0.67",
                 day + "12:30:00 score-delivered S3 firstSeenToCallbackMs=666",
                 day + "12:30:01 score-delivered S7 firstSeenToCallbackMs=1002",
                 day + "12:31:00 calibration lock failed #2"]
        photos = [(day + "12:30:01", {"timing": "auto=true reflected=true"}),
                  (day + "12:30:03", {"fix": {"was": "", "now": "S14"}}),
                  (day + "12:31:00", {"fix": {"was": "S5", "now": ""}})]
        result = summarize(lines, photos, day + "12:30:00", day + "12:31:00")
        self.assertEqual(result["callbacks"]["count"], 2)
        self.assertEqual(result["callbacks"]["median_ms"], 834)
        self.assertEqual(result["callbacks"]["over_1s"], 1)
        self.assertTrue(result["same_score_sequence"])
        self.assertEqual(result["scoring_frames"]["reused"]["count"], 1)
        self.assertEqual(result["corrections"], [[None, "S14"]])
        self.assertEqual(result["auto_frames"], {"mirrored": 1})
        self.assertEqual(result["photos"], 2)
        self.assertEqual(result["lock_failures"], 0)

    def test_empty_and_mismatched_windows(self):
        day = "2026-12-28 "
        self.assertEqual(summarize([], [], day+"11:12:00", day+"11:12:10")["callbacks"], {"count": 0})
        with self.assertRaises(ValueError):
            summarize([], [], day+"11:12:10", day+"11:12:00")


if __name__ == "__main__":
    unittest.main()
