import json
from pathlib import Path
import tempfile
import unittest
import uuid
import zipfile

from sequence_v4 import index, read_clip


class SequenceTest(unittest.TestCase):
    def setUp(self):
        src = tempfile.TemporaryDirectory()
        self.addCleanup(src.cleanup)
        self.root = Path(src.name)
        self.path = self.root / "odseq-a.zip"
        self.session = str(uuid.uuid4())

    def write(self, times=(100, 200, 300), data=b"abcd"):
        meta = dict(schema="open-darts-sequence-1", mode="auto6", session=self.session,
                    at=200, trigger="tracking", end="closed", width=2, height=2,
                    frames=[dict(time=t, id=i+1, interrupted=True) for i, t in enumerate(times)])
        with zipfile.ZipFile(self.path, "w") as archive:
            archive.writestr("manifest.json", json.dumps(meta))
            for entry in meta["frames"]:
                archive.writestr(str(entry["id"]) + ".y", data)

    def test_links_exact_photo_and_quarantines_bad_clip(self):
        self.write()
        (self.root / "odseq-b.zip").write_bytes(self.path.read_bytes())
        (self.root / "odseq-c.zip").write_bytes(b"truncated")
        photos = [dict(session=s, frame=2, path=p) for s, p in ((self.session, "a.jpg"), ("other", "b.jpg"))]
        (self.root / "photos.jsonl").write_text("\n".join(map(json.dumps, photos)))
        result = index(self.root, self.root, previews=True)
        self.assertEqual((1, 1, 1), (result["clips"], result["duplicates"], len(result["invalid"])))
        row = json.loads((self.root / "sequences.jsonl").read_text())
        self.assertEqual(["a.jpg"], row["linked_photos"])
        self.assertFalse(row["score_hint"])
        self.assertTrue(row["tracking_loss"])
        self.assertFalse(row["complete_context"])
        self.assertEqual("reserve", row["split"])
        self.assertTrue(Path(row["preview"]).exists())

    def test_bad_order_and_short_frame_rejected(self):
        self.write(times=(200, 150))
        with self.assertRaises(ValueError):
            read_clip(self.path)
        self.write(data=b"abc")
        with self.assertRaises(ValueError):
            read_clip(self.path)
