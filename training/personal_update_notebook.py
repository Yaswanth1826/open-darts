"""Generate a private Kaggle notebook with the exact local helpers embedded."""
import argparse
import json
from pathlib import Path
from textwrap import dedent

from pack_personal_update import SHA256

HERE = Path(__file__).parent


def notebook():
    cells = []

    def cell(text, kind="code"):
        source = dedent(text).strip() + "\n"
        data = dict(cell_type=kind, source=source.splitlines(keepends=True), metadata={})
        if kind == "code":
            compile(source, "cell", "exec")
            data.update(outputs=[], execution_count=None)
        cells.append(data)

    cell("""
        # Open Darts Personal update

        Attach two private datasets, **darts-mine-all v1** and **darts-mine-after-ab v1**.
        Use one GPU with Internet on for YOLOX and dependencies. Keep both inputs and outputs private.

        This fine-tune starts from the best Personal v1 weights with a new optimizer.
        The validation split stays fixed. Holdout2 is reserved. The new camera sessions
        now belong to training, so use fresh games for the next field evaluation.
    """, "markdown")
    cell("""
        import os, sys, shutil, subprocess, tempfile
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
        def run(*cmd, cwd=scratch):
            subprocess.run([str(x) for x in cmd], cwd=cwd, check=True)
    """)
    cell((HERE / "kaggle_personal_inputs.py").read_text(encoding="utf-8") +
         f'\nmix, sizes, checkpoint = prepare_inputs(INPUT, scratch, "{SHA256}")')
    cell("""
        if sizes != dict(train=48180, val=739, test=238):
            raise ValueError(f"Unexpected Personal v2 split sizes: {sizes}")
        start = torch.load(checkpoint, map_location="cpu", weights_only=False)
        if start["start_epoch"] != 25 or start["model"]["head.cls_preds.0.weight"].shape[0] != 5:
            raise ValueError("Expected the five-class Personal v1 epoch 25 checkpoint")
        print("Verified Personal v1", checkpoint.name, "epoch", start["start_epoch"], "AP", start["best_ap"])
        del start
    """)
    scripts = ["yolox_darts/to_coco.py", "yolox_darts/exp_darts.py",
               "yolox_darts/export_tflite.py", "fold_personal_rgb.py"]
    cell("# Local helpers bundled with this notebook.\n" + "\n".join(
        f'(scratch / "{Path(s).name}").write_text({(HERE / s).read_text(encoding="utf-8")!r}, encoding="utf-8")'
        for s in scripts))
    cell("""
        run(sys.executable, scratch / "to_coco.py", mix)
        for part in ("train", "val"):
            coco = json.loads((mix / "annotations" / f"instances_{part}.json").read_bytes())
            if len(coco["images"]) != sizes[part] or len(coco["annotations"]) < 4 * sizes[part]:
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
        # A new schedule avoids restoring epoch 25 and the v1 optimizer.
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
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    with args.out.open("x", encoding="utf-8") as file:
        json.dump(notebook(), file, indent=1)
