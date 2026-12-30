"""Camera health counters should work across old and new phone logs."""
import unittest

from audit_auto_visits import interruption_causes, miss_reviews


class CameraHealthTests(unittest.TestCase):
    def test_interruption_causes_preserve_the_old_total(self):
        lines = [
            "auto4 interrupted video=1 reacquiring",
            "auto5 interrupted video=2 reacquiring tickGapMs=null lostAlignment=true",
            "auto5 interrupted video=3 reacquiring tickGapMs=750 lostAlignment=false",
            "auto5 interrupted video=4 reacquiring tickGapMs=600 lostAlignment=true",
            "auto5 blank start at=40 darts=3 interrupted=true",
        ]
        self.assertEqual(interruption_causes(lines), {"unknown": 1, "alignment": 1, "gap": 1, "both": 1})

    def test_strong_evidence_is_separate_from_a_score_change(self):
        lines = [
            "miss review proposed=D4 first=123 at=150 strong=false",
            "miss review proposed=D4 first=123 at=200 strong=true",
            "miss review proposed=D4 first=123 at=250 strong=true",
            "miss review applied=D4 automatic=true first=123",
            "miss review reverted first=123",
            "miss review proposed=D4 first=456 at=500 strong=true",
            "miss review proposed=D2 first=789 at=800 strong=false",
            "miss review applied=D2 automatic=false first=789",
        ]
        self.assertEqual(miss_reviews(lines), {"proposed": 3, "strong": 2, "automatic": 1,
                                               "reverted": 1, "confirmed": 1})
        self.assertFalse(miss_reviews(["score-delivered Miss firstSeenToCallbackMs=300"]))


if __name__ == "__main__":
    unittest.main()
