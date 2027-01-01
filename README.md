# Open Darts

Open Darts is an Android darts companion with local gameplay. It supports multiple game modes, multiplayer, manual scoring and camera-based automatic scoring.

## Features

- **Games:** X01 (101-1001, straight/double/master in and out, legs and sets, checkout suggestions), Cricket (standard, cut-throat, no-score), Around the Clock (with skip and doubles-only variants) and Count Up.
- **Multiplayer:** 1-8 players on one device, saved player names, per-turn undo, averages and highest visits. An unfinished game is saved after every dart: press Back to pause it and pick it up again with "Resume game" on the home screen, even after the app was closed.
- **Stats:** every finished game is kept on the phone (the latest 300). The Stats tab shows each player's X01 average (over all darts), best visit, 60+/100+/140+/180 visits and checkout percentage, plus the list of games with a per-game breakdown. An undone win is taken back out; games can be deleted one by one or all at once.
- **Home and flow:** four colour-coded categories (X01, Cricket, Practice, Party), a player picker with a tick-to-select roster, and a rules sheet (match mode, in/out, scoring method) before every game.
- **Manual scoring:** a full keypad (miss, bulls, singles, doubles and trebles) with Undo and Next player. The AI button in the game header switches between camera and keypad at any time.
- **Camera scoring:** point the phone at the board, the app finds the board automatically (no calibration taps), and darts are detected and scored automatically. "Rescan board", "Align board by hand" and a four-tap setup are in the game menu as fallbacks. Any dart can be corrected by hand (Undo, then switch to the keypad) and a Miss / Next player button covers bounce-outs.

## Architecture

- `core/` - pure Kotlin JVM module: game engines, board geometry and homography, and the classical-CV dart tracker. Fully unit-tested without Android (`./gradlew :core:test`). Includes a synthetic perspective renderer used to test camera accuracy on all 62 scoring areas.
- `app/` - Jetpack Compose UI, CameraX capture, calibration and session state.

## X01 visit stats

Each X01 visit scoring at least 60 is counted in its highest scoring band. The ranges are 60-99, 100-139, 140-179 and exactly 180. A 156 counts once in 140+. The top three bands are recovered from older records. Their 60+ count is unavailable because the original records did not keep reliable visit boundaries.

## Camera accuracy

The [Build 5 camera notes](training/auto5_build5.md) describe the field cases, replays and remaining release checks. Real-world accuracy depends on lighting, camera angle and board condition, so expect to tune and to use manual correction occasionally. Tips: mount the phone steady, put the phone beside the board, a little to one side and facing across it (anything from straight-on to about 70 degrees to the side works, and the app tells you if the angle, distance or framing is off), use even light without strong glare, keep the 20 roughly at the top, and tap Rescan if the phone or board moves.

### Camera model files

Debug and release use one pipeline. BoardNet supplies the pose, Personal RGB v2 reads the tips, and the full-board and crop ShaftNet models check temporal changes. The Gradle staging task includes only these four weights.

* Keep `boardnet.tflite` in `app/src/main/assets/`.
* Supply the private `personal_rgb_v2.tflite`, `shaft_auto3.tflite` and `shaft_auto4.tflite` in `app/src/debug/assets/` before building either variant. Keep these out of git.
* A source-only debug build can run the keypad and tests. Camera scoring stays unavailable without the models. The release task fails if any of the four files are absent. For the manual release workflow, set the repository secrets `CAMERA_MODELS_URL` to a private, short-lived HTTPS link to a ZIP with those three files at its root and `CAMERA_MODELS_SHA256` to the ZIP checksum. The runner verifies the archive before reading the three files. Local builds read the existing files directly.

## Requirements

- Android Studio with Android SDK 36 and Build Tools 36.0.0 installed
- JDK 17 for the Android Gradle build (the app itself targets Android API 26+)
- Internet access on the first build to download Gradle dependencies

## Build and test

Open this folder in Android Studio, allow Gradle sync, then run the `app` configuration on an emulator or device.

Run unit tests from the project root:

```bash
./gradlew test
```

Build a debug APK:

```bash
./gradlew assembleDebug
```

The APK will be at `app/build/outputs/apk/debug/app-debug.apk` after a successful build.

## Release checks

With the private files present, run `./gradlew :app:bundleRelease :app:verifyReleasePageSizes`. The verification task checks the bundle configuration and every 64-bit native library for 16 KB compatibility. See [release testing](training/android_release_checks.md) for signing, Play test purchases and device checks.

## Camera data and access

A free camera game counts at the first accepted camera score, including a bull-off measurement. Setup, permission requests and keypad scores cost nothing. Switching input, resuming, correcting a score or restarting the match keeps the same trial. A rematch starts a new game.

Scoring runs on the phone. The app uses Firebase and Play Billing for account and camera access features. Training photos are saved locally when collection is enabled. Debug builds default to collecting them. Release builds default to off on a fresh install. Check the camera menu before playing. Impact sequence recording is a separate debug option.

## Licences and credits

[NOTICE.txt](NOTICE.txt) lists the training software, font and libraries. In the app, see **Settings > About > Open-source notices**.

The four [camera models](#camera-model-files) use the project's own dartboard captures. Personal RGB v2 builds on a YOLOX Tiny checkpoint initialized with general COCO weights and trained on personal darts photos. The two ShaftNet exports share a checkpoint trained on pairs of personal frames. BoardNet uses personal board images and synthetic augmentation. See the [Personal training record](training/personal_rgb_recovery.md#personal-fine-tune) and [ShaftNet training record](training/temporal_results.md#how-the-experiment-works).

The older `app/src/main/assets/dartnet.tflite` is used by offline evaluation scripts and excluded from the app. No AGPL (Ultralytics) model or code is in the app. Older commits of this repository still contain the previous YOLOv8 files, so keep the repository private (or rewrite its history) before making it public.

**Detector training (YOLOX).** `training/yolox_darts/` trains and exports the detector: `to_coco.py` turns the YOLO-format mix into COCO labels, `exp_darts.py` is the YOLOX setup (tiny or nano, 5 classes, no flips so the corner labels never swap) and `export_tflite.py` writes a `dartnet.tflite` in the layout the app already reads (RGB 0..1 in, `[4 + 5, candidates]` out). Run it with `training/kaggle_yolox.ipynb` on Kaggle (T4, Internet on, links in cell 1; push the repo first because the notebook clones it). Use those exports for offline comparisons.

## Build an APK without installing Android Studio

This repository includes a GitHub Actions workflow at `.github/workflows/build-apk.yml`.

1. Create a new GitHub repository for Open Darts.
2. Upload the extracted project files (including the hidden `.github` folder) to the repository and commit them to `main`.
3. Open the repository's **Actions** tab and select **Build Open Darts APK**.
4. Click **Run workflow** and wait for the build to finish.
5. Open the completed workflow run and download the `open-darts-debug-apk` artifact.
6. Extract that downloaded artifact ZIP. It contains `app-debug.apk`.
7. Transfer `app-debug.apk` to your Android phone and install it. Android may ask you to allow installation from the file manager/browser you used.

The APK is a debug build for testing. It is not a Play Store release. The cloud build runs on GitHub's hosted runner, so Android Studio and the Android SDK are not needed on your Windows PC.

## Historical training workflow

Earlier experiments and archived weights used two public datasets. These credits apply to that work.

- W. McNally, P. Walters, K. Vats, A. Wong and J. McPhee, [DeepDarts](https://arxiv.org/abs/2105.09880), CVSports 2021. [Dataset on IEEE DataPort](https://ieee-dataport.org/open-access/deepdarts-dataset). The current board geometry retains the four-point calibration convention.
- Ercan Akyürek, [dartscribe](https://huggingface.co/datasets/geforcefan/dartscribe), [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). The earlier pipeline converted annotations to board-corner and dart-tip labels and mixed the examples with other training data.

The following notebooks and tip-refiner experiments predate the current four-model package. See [the Build 5 notes](training/auto5_build5.md) for active models and review criteria.

To create the model without your own GPU, open `training/darts_training.ipynb` in Google Colab (free T4 GPU) and follow the steps. `training/kaggle_training.ipynb` is the same pipeline for Kaggle (import it with File > Import notebook, switch GPU and Internet on in the session options, paste the Drive share links of `cropped_images.zip` (and optionally `yolo_darts.tar` and an earlier `best.pt`) into its first cell, then **Save Version > Save & Run All**: Kaggle runs it on its server even when your PC sleeps, and the Output tab holds `dartnet.tflite`, `tiprefine.tflite` and `best.pt`). It trains on the public [DeepDarts dataset](https://ieee-dataport.org/open-access/deepdarts-dataset) (check its terms for your use) and can include your own labelled pictures. The DeepDarts pictures are all flattened square-on, so the notebook also generates side-view copies (`prepare_deepdarts.py --oblique 2`) so the network can find the board in a raw side-on frame; `training/eval_oblique.py` measures how a model copes with different side angles. The camera screen has zoom buttons (0.5x on phones with an ultra wide lens, 1x to 5x) and pinch zoom; the choice is remembered. Zoom out if the board is cut off, zoom in if it is small. When the network marks a dart on its barrel instead of the tip, `DartAxis` works out from the board's perspective which way a dart points and keeps only the mark nearest the board. To teach it your own board, phone and room, play with **Collect training photos** on in the camera menu: the app saves a photo at every dart, when the board empties and every few seconds, each with the corners and darts the network found. Whenever you correct a dart in the editor, the app also keeps the latest picture as a `...-fix.jpg` (it ignores the 700 cap, up to 100 more) noting what the camera said and what you chose, so the darts the network gets wrong become the first photos in `label_photos.py`, with the area you named marked. Copy `Pictures/OpenDarts/Training` from the phone to your PC, then run `python training/label_photos.py Training` (needs `pip install opencv-python`) to click the dart tips right in each photo, and `python training/from_captures.py Training --out my_photos`. To measure the model on your own photos run `python training/eval_real.py Training`: it reports score accuracy, recall, precision and tip error in mm (with and without the barrel filter) and lists the photos that went wrong. Zip `my_photos`, put it in Drive as `darts/my_photos.zip` and run the last cells of the notebook, which fine-tune the existing model with your pictures (a tenth of them is held back to measure the result). The public [dartscribe](https://huggingface.co/datasets/geforcefan/dartscribe) set has side-view photos with clear-flight darts and the 81 wire crossings of the board in every picture, so `training/prepare_dartscribe.py` turns it into corner and dart-tip labels with no clicking (`--download DIR` fetches a public copy of it from a Hugging Face bucket, about 2 GB with plain HTTP, then `--dataset-dir DIR --out yolo_darts` adds it to the training folder after `prepare_deepdarts.py`; whole sessions go to one split). An optional second stage refines the tips: `training/make_tip_patches.py` cuts close-ups of every labelled tip out of the flattened pictures and `training/train_tip.py` trains a small network that says how far a detected mark is from the real tip (and whether it is a tip at all). `eval_real.py --tips tiprefine.tflite` measures it on your own photos. Even a few hundred checked photos make a visible difference, because the side-on accuracy otherwise comes from synthetic warps only. These older weights are excluded from app builds.
