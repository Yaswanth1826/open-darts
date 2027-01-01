"""Camera health counters should work across old and new phone logs."""
import io
import json
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory

from audit_auto_visits import audit, decisions, interruption_causes, miss_reviews


class CameraHealthTests(unittest.TestCase):
    def test_video_edit_and_revert_do_not_rewrite_the_first_result(self):
        lines = [
            "auto5 game id=4 first=340 at=700 hit=S20 result=SCORED",
            "score review proposed=D20 first=340 at=1720 was=S20 frames=15 strong=true",
            "score review applied=D20 was=S20 automatic=true first=340 at=1900 frames=15",
            "score review reverted=S20 first=340 at=2400",
        ]
        events = decisions(lines)
        self.assertEqual(["tip", "score_review", "score_edit", "score_revert"], [e["event"] for e in events])
        self.assertEqual("S20", events[0]["hit"])
        self.assertEqual("15", events[2]["frames"])
        self.assertEqual({"proposed": 1, "strong": 1, "automatic": 1, "reverted": 1}, miss_reviews(lines))

    def test_standalone_log_does_not_mix_in_other_sessions(self):
        with TemporaryDirectory() as folder, redirect_stdout(io.StringIO()):
            log = Path(folder) / "dartnet_log-session.txt"
            log.write_text("2027-01-01 18:14:36 auto5 correction at=2110 was=S5 now=S12 x=-14.3 y=74.3\n",
                           encoding="utf-8-sig")
            (Path(folder) / "dartnet_log-other.txt").write_text("another game", encoding="utf-8")
            timeline = Path(folder) / "events.jsonl"
            audit(log, timeline)
            self.assertEqual("S12", json.loads(timeline.read_text(encoding="utf-8"))["now"])

    def test_log_only_edit_preserves_the_original_camera_call(self):
        events = decisions([
            "auto5 game id=9 first=105 at=460 hit=S5 result=SCORED",
            "auto5 correction at=2110 was=S5 now=S12 x=-14.3 y=74.3",
            "auto5 correction at=3500 was=S3 now=- x=null y=null",
        ])
        self.assertEqual(["tip", "correction", "correction"], [e["event"] for e in events])
        self.assertEqual("S5", events[0]["hit"])
        self.assertEqual(("S5", "S12", "-14.3"), tuple(events[1][k] for k in ("was", "now", "x")))
        self.assertEqual("-", events[2]["now"])

    def test_manual_advance_and_help_are_not_automatic_clears(self):
        events = decisions([
            "auto5 clear help at=100 darts=2 rejected=6 remaining=null removed=95 method=BOARD",
            "auto5 manual next at=200",
            "manual board clear at=300",
            "auto5 pull callback at=400 player=0 hits=2 next=1 deferred=false",
            "auto5 pull retry at=500 darts=1 rejected=2 remaining=15 removed=10 method=BOARD",
        ])
        self.assertEqual(["clear_help", "manual_next", "manual_clear", "pull", "pull_retry"],
                         [e["event"] for e in events])
        self.assertEqual("null", events[0]["remaining"])
        self.assertEqual("95", events[0]["removed"])

    def test_pull_and_reveal_edit_are_separate_from_first_score(self):
        rows = decisions([
            "auto5 game id=7 first=100 at=200 hit=T20 result=REVEALED",
            "auto5 pull callback at=400 player=0 hits=2 next=0 deferred=true",
            "auto5 reveal first=100 slot=1 asNew=false hit=T20 at=500",
            "camera deferred pull at=501 next=1",
        ])
        self.assertEqual(["tip", "pull", "reveal_edit", "deferred_pull"], [r["event"] for r in rows])
        self.assertEqual("REVEALED", rows[0]["result"])
        self.assertEqual("100", rows[2]["first"])
        self.assertEqual("1", rows[-1]["next"])

    def test_decisions_preserve_same_frame_darts_and_do_not_guess_missing_links(self):
        events = decisions([
            "auto5 game id=1 first=100 at=540 hit=S20 result=SCORED",
            "score-delivered S20 firstSeenToCallbackMs=444 first=100 frameAt=420 video=8 session=test",
            "auto5 game id=2 first=100 at=545 hit=S20 result=REVEALED",
            "score-delivered S20 firstSeenToCallbackMs=446 first=100 frameAt=420 video=8 session=test",
            "auto5 game id=3 first=105 at=548 hit=S5 result=REJECTED",
            "score-delivered S5 firstSeenToCallbackMs=450 first=106 video=9 session=test",
        ])
        self.assertEqual([e["result"] for e in events], ["SCORED", "REVEALED", "REJECTED"])
        self.assertEqual([e.get("video") for e in events], ["8", "8", None])
        self.assertFalse(decisions(["score-delivered S20 firstSeenToCallbackMs=345"]))

    def test_close_reveal_is_only_a_tracker_decision(self):
        rows = decisions([
            "auto5 close shaft at=100",
            "auto5 close reveal first=1100 at=1500 hit=S7",
            "auto5 game id=4 first=1100 at=1800 result=REJECTED hit=S7",
        ])
        self.assertEqual(["overlap_hint", "overlap_tip", "tip"], [r["event"] for r in rows])
        self.assertEqual("REJECTED", rows[-1]["result"])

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
