import json
from pathlib import Path
import tempfile
import unittest
import uuid
import zipfile

from review_sequences import build
from sequence_v4 import index


class ReviewTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.session = str(uuid.uuid4())
        self.index = self.root / "sequences.jsonl"
        self.out = self.root / "review"

    def clip(self, ids, offset=0):
        meta = dict(schema="open-darts-sequence-1", mode="auto5", session=self.session,
                    at=100*ids[0], trigger="motion", end="complete", width=2, height=2,
                    frames=[dict(time=i*100, id=i, interrupted=False,
                                 hint=dict(scores=["</script>"])) for i in ids])
        with zipfile.ZipFile(self.root / f"odseq-{ids[0]}.zip", "w") as archive:
            archive.writestr("manifest.json", json.dumps(meta))
            for i in ids:
                archive.writestr(f"{i}.y", bytes([i+offset])*4)

    def test_overlap_links_exact_frames_once_and_preserves_distinct_decisions(self):
        self.clip([1, 2])
        self.clip([2, 3])
        index(self.root, self.root)
        log = self.root / "timeline.jsonl"
        event = dict(session=self.session, video="2", frameAt="200", hit="S1", result="SCORED")
        log.write_text("\n".join(map(json.dumps, [event, dict(event, result="REVEALED"),
                       dict(event, frameAt="201"), dict(event, session="other"), dict(event, video="7")])))
        summary = build(self.index, self.out, log)
        self.assertEqual(dict(clips=2, frames=3, overlaps=1, linked_decisions=2, unmatched_decisions=3), summary)
        self.assertEqual(3, len(list((self.out / "frames").glob("*.png"))))
        page = (self.out / "index.html").read_text(encoding="utf-8")
        self.assertNotIn("odseq-1.zip", page)
        payload = page.split('type="application/json">')[1].split("</script>")[0]
        frame = json.loads(payload)["frames"][self.session + "-2"]
        self.assertEqual(["</script>"], frame["hint"]["scores"])
        self.assertEqual(["SCORED", "REVEALED"], [d["result"] for d in frame["decisions"]])
        with self.assertRaises(FileExistsError):
            build(self.index, self.out)

    def test_conflicting_shared_frame_and_changed_archive_fail_closed(self):
        self.clip([1, 2])
        self.clip([2, 3], offset=1)
        index(self.root, self.root)
        with self.assertRaisesRegex(ValueError, "overlapping"):
            build(self.index, self.out)
        self.clip([1, 2], offset=7)
        with self.assertRaisesRegex(ValueError, "differs from index"):
            build(self.index, self.root / "other")
