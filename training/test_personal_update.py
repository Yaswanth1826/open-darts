import contextlib
import hashlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import zipfile

from kaggle_personal_inputs import prepare_inputs, recovered_best
from kaggle_progress import run_logged
from pack_personal_update import checked_rows, defer_for_review
from personal_update_notebook import RECOVERED_SHA256, notebook
from screen_personal_update import review_queue, unexplained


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

    def test_recovery_requires_exact_best_and_never_uses_latest(self):
        run = self.root / "private" / "YOLOX_outputs" / "dartnet"
        run.mkdir(parents=True)
        (run / "latest_ckpt.pth").write_bytes(b"example")
        best = run / "best_ckpt.pth"
        for content in (None, b"wrong"):
            if content:
                best.write_bytes(content)
            with self.assertRaisesRegex(ValueError, "exact Personal"):
                recovered_best(self.root, self.sha)
        best.write_bytes(b"example")
        self.assertEqual(recovered_best(self.root, self.sha), best)
        (self.root / best.name).write_bytes(b"example")
        with self.assertRaisesRegex(ValueError, "exact Personal"):
            recovered_best(self.root, self.sha)

    def test_recovery_notebook_checks_epoch_two_before_new_schedule(self):
        code = "\n".join("".join(c["source"]) for c in notebook(recovered=True)["cells"]
                         if c["cell_type"] == "code")
        check = code.index(f'checkpoint = recovered_best(INPUT, "{RECOVERED_SHA256}")')
        self.assertLess(code.index("= prepare_inputs(INPUT"), check)
        self.assertLess(check, code.index("start = torch.load(checkpoint"))
        self.assertIn('start["start_epoch"] != 2 or', code)
        self.assertIn("EPOCHS, BATCH = 10, 16", code)
        self.assertNotIn('"--resume"', code)

    def test_process_output_exceeds_pipe_capacity_and_preserves_exit_status(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output), self.assertRaises(subprocess.CalledProcessError) as error:
            run_logged(sys.executable, "-c",
                       'import sys; print("x"*150000); print("tail", file=sys.stderr); sys.exit(4)',
                       cwd=self.temp)
        self.assertEqual(error.exception.returncode, 4)
        self.assertEqual(output.getvalue().splitlines()[-2:], ["x" * 150000, "tail"])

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

    def test_screen_queues_unexplained_marks_without_replacing_contacts(self):
        points = [[0, 0]]
        candidates = [[2, 1, .9], [0, 20, .5], [40, 0, .8]]
        extra = unexplained(points, candidates)
        self.assertEqual(extra, [candidates[2]])
        self.assertEqual(unexplained([], candidates), [candidates[0], candidates[2]])
        result = review_queue([dict(path="one", pixels="a", extra=[]),
                               dict(path="two", pixels="b", extra=extra)])
        self.assertEqual(len(result), 1)
        self.assertEqual(result[0]["path"], "two")
        self.assertNotIn("darts", result[0])
        self.assertTrue(result[0]["manual_contacts"])

    def test_defer_only_identified_photos_and_keep_originals(self):
        rows = [dict(path="one", pixels="a"), dict(path="two", pixels="b")]
        self.assertEqual(defer_for_review(rows, [rows[1]]), rows[:1])
        self.assertEqual(len(rows), 2)
        for queue in ([dict(path="one", pixels="b")], [rows[0], rows[0]]):
            with self.assertRaises(ValueError):
                defer_for_review(rows, queue)

    def test_generated_cells_compile_and_require_verified_weights(self):
        code = "\n".join("".join(c["source"]) for c in notebook()["cells"] if c["cell_type"] == "code")
        self.assertIn('"-c", checkpoint', code)
        self.assertNotIn('"--resume"', code)
        self.assertNotIn("yolox_tiny.pth", code)
        self.assertIn('scratch / "fold_personal_rgb.py"', code)

    def test_notebook_rejects_split_drift_and_wrong_start(self):
        source = next("".join(c["source"]) for c in notebook()["cells"]
                      if "start = torch.load(" in "".join(c["source"]))
        load = Mock()
        env = dict(sizes=dict(train=48180, val=739, test=239), checkpoint=Path("v1.pth"),
                   torch=SimpleNamespace(load=load))
        with self.assertRaisesRegex(ValueError, "split sizes"):
            exec(source, env)
        load.assert_not_called()
        env["sizes"]["test"] = 238
        for epoch, classes in [(24, 5), (25, 4), (25, 5)]:
            load.return_value = dict(start_epoch=epoch, best_ap=.83, model={
                "head.cls_preds.0.weight": SimpleNamespace(shape=(classes, 96, 1, 1))})
            if (epoch, classes) == (25, 5):
                exec(source, env)
            else:
                with self.assertRaisesRegex(ValueError, "five-class"):
                    exec(source, env)

    def test_notebook_keeps_recovery_files_and_stages_validation_best(self):
        source = next("".join(c["source"]) for c in notebook()["cells"]
                      if "src / \"tools/train.py\"" in "".join(c["source"]))
        work = self.temp / "working"
        def train(*args, cwd):
            self.assertEqual(cwd, work)
            self.assertEqual(args[args.index("-c") + 1], self.root / "start.pth")
            run = cwd / "YOLOX_outputs/dartnet"
            run.mkdir(parents=True)
            (run / "best_ckpt.pth").write_bytes(b"best")
            (run / "latest_ckpt.pth").write_bytes(b"last")
        exec(source, dict(run=train, scratch=self.temp, WORK=work, sys=sys, src=self.temp / "YOLOX",
                          checkpoint=self.root / "start.pth", BATCH=16, shutil=shutil, hashlib=hashlib))
        self.assertEqual((work / "best_ckpt.pth").read_bytes(), b"best")
        self.assertEqual((work / "YOLOX_outputs/dartnet/latest_ckpt.pth").read_bytes(), b"last")
