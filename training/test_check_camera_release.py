import unittest

from check_camera_release import evaluate


def visits():
    for i in range(1000):
        yield dict(id=str(i), build="rc", phone=str(i % 3), board=str(i % 2),
                   side="left" if i // 2 % 2 else "right", darts=str(i % 5), kind="visit",
                   expected=["S7", "S7", "S5"], first=["S7", "S7", "S5"], ms=[300, 500, 900],
                   stalled=False, unsafe=False, intervention=False, extra=False, clear_ms=1500)
    for i in range(3):
        yield dict(id=f"idle-{i}", build="rc", phone=str(i), kind="idle", minutes=30, phantoms=0, stalled=False)


class ReleaseTest(unittest.TestCase):
    def test_at_limits(self):
        report = evaluate(visits())
        self.assertEqual([], report["blockers"])
        self.assertEqual((3000, 1000, 500, 900), tuple(report[k] for k in ("correct", "timely", "median_ms", "p90_ms")))

    def test_missed_reveal_and_incomplete_evidence(self):
        v = next(visits())
        v["first"][1] = v["ms"][1] = None
        report = evaluate([v])
        self.assertEqual((2, 1, 0), (report["correct"], report["missed"], report["clean"]))
        self.assertIn("insufficient throws or handovers", report["blockers"])

    def test_one_wrong_player_or_idle_phantom_blocks_release(self):
        rows = list(visits())
        rows[0]["unsafe"] = True
        rows[-1]["phantoms"] = 1
        self.assertEqual(2, len(evaluate(rows)["blockers"]))

    def test_setup_and_speed_can_fail_independently_of_overall_accuracy(self):
        rows = list(visits())
        for i in (0, 60):  # four errors within one setup
            rows[i]["first"] = ["S5", "S7", "S7"]
        for row in rows[100:500]:
            row["ms"][2] = 1000
        for row in rows[:11]:
            row["clear_ms"] = -1
        self.assertEqual(3, len(evaluate(rows)["blockers"]))

    def test_no_duplicates_mixed_builds_or_missing_timing(self):
        row = next(visits())
        for other in (row, dict(row, id="2", build="next"), dict(row, id="3", ms=[0, None, 1])):
            with self.assertRaises(ValueError):
                evaluate([row, other])
