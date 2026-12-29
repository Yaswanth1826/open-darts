import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from kaggle_personal_inputs import prepare_inputs
from pack_personal_update import checked_rows
from personal_update_notebook import notebook


class PersonalUpdateTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.temp = Path(tmp.name)
        self.root = self.temp / "inputs"
        self.root.mkdir()
        self.sha = hashlib.sha256(b"example").hexdigest()
        self.splits = {"TrainingV3": "train", "Training-a": "train", "Training-b": "train",
                       "Holdout": "val", "Holdout2": "test"}

    def fixtures(self, unzip=False, missing=False):
        counts = dict(sources=1, pairs=1)
        with zipfile.ZipFile(self.root / "my_photos_all.zip", "w") as base:
            base.writestr("personal_darts.json", json.dumps(dict(
                schema="open-darts-personal-v1", splits=self.splits,
                counts={name: counts for name in self.splits})))
            for stem, part in self.splits.items():
                base.writestr(f"images/{part}/{stem}_whole.jpg", b"")
                base.writestr(f"labels/{part}/{stem}_whole.txt", b"")
        with zipfile.ZipFile(self.root / "personal_after_ab.zip", "w") as update:
            update.writestr("personal_update.json", json.dumps(dict(
                schema="open-darts-after-ab-v1", counts={"new": counts},
                weights="personal_v1_epoch25.pth", sha256=self.sha)))
            update.writestr("personal_v1_epoch25.pth", b"example")
            stem = "after_" + "a" * 64 + "_flat0"
            update.writestr(f"images/train/{stem}.jpg", b"")
            if not missing:
                update.writestr(f"labels/train/{stem}.txt", b"")
        if unzip:
            for path in self.root.glob("*.zip"):
                with zipfile.ZipFile(path) as z:
                    z.extractall(path.with_suffix(""))
                path.unlink()

    def test_merge_and_reserve_test(self):
        for unzip in (False, True):
            with self.subTest(unzip=unzip), patch.object(Path, "symlink_to", autospec=True) as link:
                self.fixtures(unzip=unzip)
                _, sizes, start = prepare_inputs(self.root, self.temp, self.sha)
                self.assertEqual(sizes, dict(train=4, val=1, test=1))
                self.assertEqual(start.read_bytes(), b"example")
                self.assertEqual(link.call_count, 10)
                self.assertTrue(all("test" not in p.parts for call in link.call_args_list for p in call.args))
                self.assertTrue(all(call.args[1].exists() for call in link.call_args_list))

    def test_require_complete_pairs_and_matching_checkpoint(self):
        self.fixtures(missing=True)
        with self.assertRaisesRegex(ValueError, "starting weights"):
            prepare_inputs(self.root, self.temp, "different")
        with self.assertRaisesRegex(ValueError, "Unpaired"):
            prepare_inputs(self.root, self.temp, self.sha)

    def test_reject_stale_audit_and_legacy_pixels(self):
        row = dict(state="reviewed", note="sample", split="reserve", pixels="abc",
                   corners=[[10, 0], [10, 20], [0, 10], [20, 10]], darts=[])
        index = self.root / "photos.jsonl"
        index.write_text(json.dumps(row) + "\n" + json.dumps(dict(row, split="train")))
        checked = self.root / "reserve_checked.jsonl"
        checked.write_text(json.dumps(row))
        with self.assertRaisesRegex(ValueError, "overlap"):
            checked_rows(self.root)
        checked.write_text("")
        with self.assertRaisesRegex(ValueError, "stale"):
            checked_rows(self.root)

    def test_generated_cells_compile_and_require_verified_weights(self):
        code = "\n".join("".join(c["source"]) for c in notebook()["cells"] if c["cell_type"] == "code")
        self.assertIn('"-c", checkpoint', code)
        self.assertNotIn('"--resume"', code)
        self.assertNotIn("yolox_tiny.pth", code)
        self.assertIn('scratch / "fold_personal_rgb.py"', code)
