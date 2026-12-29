import json
from pathlib import Path
import tempfile
import unittest

import cv2
import numpy as np

from prepare_v4 import classify, photo_record, queue_item
from label_photos import Photo
from audit_v4 import audit, side


class CaptureTest(unittest.TestCase):
    def test_batch_children_are_distinct_reserved_sources(self):
        from prepare_v4 import sources, SPLITS
        root = self.photo.parent
        batch = root / "Training-auto-5-plus"
        for path in (batch / "Training-auto7", batch / "Training-collection-v4-with-video",
                     root / "Training-auto6", root / "To_Delete"):
            path.mkdir(parents=True)
        self.assertEqual(["Training-auto7", "Training-collection-v4-with-video", "Training-auto6"],
                         [f.name for f in sources(root) if f.name not in SPLITS])


    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.photo = Path(folder.name) / "photo.jpg"
        self.labels = self.photo.with_suffix(".labels.json")
        self.meta = {"corners": [[42, 4], [58, 96], [4, 58], [96, 42]], "darts": [[23, 45]],
                     "note": "fix-missed-T20", "fix": {"now": "T20", "nowPixel": [50, 20]}}
        self.write()

    def write(self):
        data = cv2.imencode(".jpg", np.zeros((100, 100, 3), np.uint8))[1].tobytes()
        comment = json.dumps(self.meta).encode()
        self.photo.write_bytes(data[:2] + b"\xff\xfe" + (len(comment) + 2).to_bytes(2, "big") + comment + data[2:])

    def test_requires_human_contacts(self):
        record = dict(photo_record(self.photo), source="Training-auto7")
        self.assertEqual("review", record["state"])
        self.assertNotIn("darts", record)
        self.assertEqual([], Photo(str(self.photo), queue_item(record)).darts)
        self.labels.write_text(json.dumps(dict(self.meta, reviewed=True)))
        self.assertEqual("reviewed", photo_record(self.photo)["state"])
        self.meta["note"] += "-unsettled"
        self.write()
        self.assertEqual("unsettled", photo_record(self.photo)["state"])

    def test_audit_guards_training_membership(self):
        self.labels.write_text(json.dumps(dict(self.meta, reviewed=True)))
        item = dict(photo_record(self.photo), source="TrainingV3", split="train")
        self.assertEqual("middle", side(item["corners"]))
        folder = self.photo.parent
        for name in ("photos.jsonl", "train.jsonl"):
            (folder / name).write_text(json.dumps(item))
        self.assertEqual({"middle": 1}, audit(folder)["reviewed_train"])
        with (folder / "photos.jsonl").open("a") as out:
            out.write("\n" + json.dumps(dict(item, split="legacy_val")))
        with self.assertRaises(ValueError):
            audit(folder)

    def test_reserve_keeps_correction_centers_out_and_preserves_originals(self):
        from audit_v4 import review_reasons
        folder = self.photo.parent
        self.labels.write_text(json.dumps(dict(self.meta, reviewed=True, darts=[[50, 20]])))
        before = self.labels.read_bytes()
        item = dict(photo_record(self.photo), source="Training-auto7", split="reserve")
        self.assertIn("matches correction center exactly", review_reasons(item))
        train = dict(item, pixels="legacy", split="train", source="TrainingV3")
        clean = dict(item, pixels="new", darts=[[48, 23]])
        (folder / "train.jsonl").write_text(json.dumps(train))
        (folder / "photos.jsonl").write_text("\n".join(map(json.dumps, [train, item, clean])))
        data = audit(folder)
        self.assertEqual(1, data["reserve_checked"])
        self.assertEqual(1, data["reserve_recheck"])
        self.assertEqual(clean, json.loads((folder / "reserve_checked.jsonl").read_text()))
        self.assertEqual(before, self.labels.read_bytes())

    def test_far_or_repeated_contact_requires_review(self):
        from audit_v4 import review_reasons
        item = dict(self.meta, path=str(self.photo), state="reviewed", darts=[[0, 0], [0.1, 0.1]])
        flags = review_reasons(item)
        self.assertIn("check far mark beyond 230 mm", flags)
        self.assertIn("contacts within 1.5 mm", flags)

    def test_invalid_point_and_skip(self):
        for state, fields in [("invalid", dict(darts=[[105, 23]])), ("skip", dict(skip=True))]:
            self.labels.write_text(json.dumps(dict(self.meta, reviewed=True, **fields)))
            self.assertEqual(state, photo_record(self.photo)["state"])

    def test_identical_pixels_excluded_across_splits(self):
        first = dict(photo_record(self.photo), source="TrainingV3", split="train", state="reviewed")
        self.meta["note"] = "sample"
        self.write()
        second = dict(photo_record(self.photo), source="Holdout", split="legacy_val", state="skip")
        new = dict(first, source="Training-auto7", split="reserve")
        classify([first, second, new])
        self.assertEqual(("duplicate", "skip", "legacy_overlap"),
                         (first["state"], second["state"], new["state"]))
