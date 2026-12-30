"""Generate a private Kaggle notebook with the exact local helpers embedded."""
import argparse
import json
from pathlib import Path
from textwrap import dedent

from pack_personal_update import SHA256

HERE = Path(__file__).parent
RECOVERED_SHA256 = "b33521faf91918d3f453400abcc852c56b36375e1f7d0d251ee57607e850d432"


def notebook(recovered=False):
    cells = []

    def cell(text, kind="code"):
        source = dedent(text).strip() + "\n"
        data = dict(cell_type=kind, source=source.splitlines(keepends=True), metadata={})
        if kind == "code":
            compile(source, "cell", "exec")
            data.update(outputs=[], execution_count=None)
        cells.append(data)

    start_name, epoch = ("Personal v2", 2) if recovered else ("Personal v1", 25)
    cell(f"""
        # Open Darts Personal update

        Attach two private datasets, **darts-mine-all v1** and **darts-mine-after-ab v1**.
        Use one GPU with Internet on for YOLOX and dependencies. Keep both inputs and outputs private.

        {"Also attach the private checkpoint dataset **darts-personal-v2-epoch2 v1**." if recovered else ""}
        This fine-tune starts from the best {start_name} weights (epoch {epoch}) with a new optimizer.
        The validation split stays fixed. Holdout2 is reserved. The new camera sessions
        now belong to training, so use fresh games for the next field evaluation.
    """, "markdown")
    cell("""
        import sys, shutil, tempfile
        from functools import partial
        from pathlib import Path
        import torch

        EPOCHS, BATCH = 10, 16
        INPUT, WORK = Path("/kaggle/input"), Path("/kaggle/working")
        TEMP = Path("/kaggle/temp") if Path("/kaggle/temp").is_dir() else Path("/tmp")
        if not torch.cuda.is_available():
            raise RuntimeError("Enable a GPU accelerator and restart the notebook")
        print(torch.cuda.get_device_name(0))
        scratch = Path(tempfile.mkdtemp(dir=TEMP))
        src = scratch / "YOLOX"
    """)
    cell((HERE / "kaggle_progress.py").read_text(encoding="utf-8") +
         '\nrun = partial(run_logged, cwd=scratch)')
    cell((HERE / "kaggle_personal_inputs.py").read_text(encoding="utf-8") +
         f'\nmix, sizes, checkpoint = prepare_inputs(INPUT, scratch, "{SHA256}")' +
         (f'\ncheckpoint = recovered_best(INPUT, "{RECOVERED_SHA256}")' if recovered else ""))
    cell(f"""
        if sizes != dict(train=48180, val=739, test=238):
            raise ValueError(f"Unexpected Personal v2 split sizes: {{sizes}}")
        start = torch.load(checkpoint, map_location="cpu", weights_only=False)
        if start["start_epoch"] != {epoch} or start["model"]["head.cls_preds.0.weight"].shape[0] != 5:
            raise ValueError("Expected the five-class {start_name} epoch {epoch} checkpoint")
        print("Verified {start_name}", checkpoint, "epoch", start["start_epoch"], "AP", start["best_ap"], flush=True)
        del start
    """)
    scripts = ["yolox_darts/to_coco.py", "yolox_darts/exp_darts.py",
               "yolox_darts/export_tflite.py", "fold_personal_rgb.py"]
    cell("# Local helpers bundled with this notebook.\n" + "\n".join(
        f'(scratch / "{Path(s).name}").write_text({(HERE / s).read_text(encoding="utf-8")!r}, encoding="utf-8")'
        for s in scripts))
    cell("""
        run(sys.executable, scratch / "to_coco.py", mix)
        for part, expected in (("train", 259392), ("val", 4094)):
            coco = json.loads((mix / "annotations" / f"instances_{part}.json").read_bytes())
            if len(coco["images"]) != sizes[part] or len(coco["annotations"]) != expected:
                raise ValueError(f"Conversion dropped training data in {part}")
            print(part, len(coco["images"]), "images", len(coco["annotations"]), "annotations")
        del coco
        run(sys.executable, "-m", "pip", "-q", "install", "pandas", "pyyaml", "loguru",
            "tabulate", "thop", "pycocotools", "tensorboard")
        run("git", "clone", "-q", "https://github.com/Megvii-BaseDetection/YOLOX.git", src)
        run("git", "checkout", "-q", "6ddff48", cwd=src)
        os.environ.update(PYTHONPATH=str(src) + os.pathsep + os.environ.get("PYTHONPATH", ""),
                          DARTNET_DATA=str(mix), DARTNET_SIZE="tiny", DARTNET_INPUT="640",
                          DARTNET_EPOCHS=str(EPOCHS), TORCH_FORCE_NO_WEIGHTS_ONLY_LOAD="1")
    """)
    cell("""
        # Train ten new epochs without restoring the previous optimizer or schedule.
        # The checkpoint hash was pinned before enabling the YOLOX loader.
        exp = scratch / "exp_darts.py"
        run(sys.executable, src / "tools/train.py", "-f", exp, "-d", "1", "-b", BATCH,
            "--fp16", "-o", "-c", checkpoint, "basic_lr_per_img", "0.00003125",
            "warmup_epochs", "1", "no_aug_epochs", "2", "eval_interval", "1", cwd=WORK)
        # Keep per-epoch recovery files and the training log in Kaggle output too.
        best = WORK / "YOLOX_outputs/dartnet/best_ckpt.pth"
        if not best.is_file():
            raise RuntimeError("Training did not produce a validation best checkpoint")
        trained = WORK / "best_ckpt.pth"
        shutil.copyfile(best, trained)
        print("Saved", trained, hashlib.sha256(trained.read_bytes()).hexdigest())
    """)
    cell("""
        # Preserve the new checkpoint even if a converter changes its graph format.
        run(sys.executable, "-m", "pip", "-q", "install", "onnx", "onnxsim", "onnx2tf",
            "sng4onnx", "onnx_graphsurgeon", "tf_keras", "ai-edge-litert", "onnxruntime")
        raw, folded = WORK / "dartnet.tflite", WORK / "personal_rgb.tflite"
        run(sys.executable, scratch / "export_tflite.py", "--exp", exp, "--ckpt", trained,
            "--out", raw, "--work", scratch / "export")
        run(sys.executable, scratch / "fold_personal_rgb.py", raw, folded)
        print("Download the three files for local replay and phone checks before deployment.")
    """)
    return dict(cells=cells, nbformat=4, nbformat_minor=4,
                metadata=dict(kernelspec=dict(name="python3", display_name="Python 3", language="python")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--recovered", action="store_true", help="Start from the recovered v2 epoch 2 best")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    with args.out.open("x", encoding="utf-8") as file:
        json.dump(notebook(args.recovered), file, indent=1)
