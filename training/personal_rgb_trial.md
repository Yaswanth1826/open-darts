# Personal RGB and V4 review, 29 December 2026

**Trial decision.** Use Auto 5 in the Personal RGB APK on the same phone. The existing weights produced materially different detections because the phone behaved as though red and blue were exchanged. The specific GPU implementation responsible remains unconfirmed. Keep Auto 2 available as a rollback. Wait for on-device verification and a session-level validation split before considering new training.

## Where the difference enters

The app saves the 640 × 640 RGB input and the model's raw output before player edits. A correction can influence a training label. It cannot change this earlier tensor. The ten archived APKs checked before this build and the desktop original all contained identical Personal bytes. Re-decoding the raw tensors reproduced the phone's saved marks on all 290 diagnostic images.

The Personal training model expects BGR values in the range 0 to 255. Its exported interface accepts normalized RGB. The original graph splits the three channels, concatenates them in reverse order and scales by 255. It then groups four spatial offsets for YOLOX Focus. The CPU reference matches the PyTorch checkpoint on 22 sampled inputs with zero threshold crossings and maximum class score difference 0.000022.

TensorFlow Lite's [GPU options in Android 2.16.1](https://github.com/tensorflow/tensorflow/blob/v2.16.1/tensorflow/lite/delegates/gpu/java/src/main/java/org/tensorflow/lite/gpu/GpuDelegateFactory.java) allow reduced precision by default. The stored phone scores were representable in half precision. Rounding just the desktop output to half precision changed zero candidate sets. Intermediate rounding and different execution kernels can still cause residual variation.

| Replay on 290 original phone inputs | Frames with different tip candidates | Median per-frame mean coordinate error |
|---|---:|---:|
| Original CPU RGB vs recorded phone | 135 | 2.003 pixels |
| Original CPU with red and blue reversed vs phone | 1 | 0.074 pixels |
| Revised CPU RGB vs original CPU RGB | 0 | 0.0000043 pixels |

Candidate agreement uses confidence 0.35 and a five-pixel radius. Coordinate error averages x and y differences across the 8,400 output rows, including background. Reversed inputs also had smaller absolute class-score residuals on every frame. The one remaining difference was 0.3528 vs 0.3435 at essentially the same coordinates. These counts diagnose the difference. They do not measure accuracy.

## What ships in this build

`training/fold_personal_rgb.py` removes the split and reverse concatenation. It permutes each of the four RGB channel triples in the first convolution filter. The operation retains all trained values and leaves the input format, scaling, geometry and score decoding alone. It refuses incompatible graphs, repeated conversion and overwrites. The largest class score change on the CPU across the 290 images was 0.0000132 and the largest x/y difference was 0.000245 pixels. No candidate crossed 0.35.

The new debug-only asset is `personal_rgb.tflite`. Personal, Compare's Personal branch and Auto 5 through 7 use it when packaged. Auto 2 through 4 retain the original graph. The original five assets are still packaged, adding about 20 MB for this side-by-side trial. The two exports must always be made from the same checkpoint. Recreate the folded asset after any future Personal update.

For the new asset, GPU startup also runs the CPU once on exactly the same normalized first frame. The app keeps the CPU result and uses CPU for the camera session if the GPU is unavailable, the attempt fails, the comparison has invalid values, mean x/y error exceeds 0.5 pixels, or a class probability differs by more than 0.25. It ignores unused width and height regressions. All 290 old divergent outputs would fail this check against the RGB reference. All 290 color-matched replay comparisons would pass. The thresholds are development choices. A single initial frame can miss intermittent problems. The extra CPU run can affect startup. Later throws do not incur that extra pass.

## Checks against reviewed contact points

| Evaluation | Comparison | Correct ring and segment | Missed contacts | Extra marks | Entire image correct |
|---|---|---:|---:|---:|---:|
| 48 exact frame matches | Archived phone | 76 / 90 | 12 | 6 | 33 / 48 |
| Same frames | Revised desktop model | 81 / 90 | 8 | 1 | 39 / 48 |
| 200 new reviewed photos | Reversed colors on CPU | 200 / 244 | 33 | 8 | 161 / 200 |
| Same photos | Revised RGB on CPU | 220 / 244 | 19 | 7 | 179 / 200 |
| 119 older Holdout2 photos | Reversed colors on CPU | 110 / 151 | 27 | 3 | 83 / 119 |
| Same photos | Revised RGB on CPU | 142 / 151 | 5 | 4 | 112 / 119 |

The 48 frames match a unique reviewed photo by folder and the complete inference timing string. The viewer projects the user's labels back through the stored warp, including reflection. It opens on a phone miss where the CPU predicted S5 within one pixel of the labeled contact. These diagnostic captures disproportionately include scored throws. Nine are reflected. Four of the five phone-miss examples with strong CPU tips had no matching reviewed image. Do not extrapolate this result to a full game.

The 200-photo sample uses the first 20 reviewed images per source sorted by decoded pixel digest. Both orders use the same reviewed board corners. One photo had a questionable fourth contact. After excluding it the counts are 218 vs 198 correct out of 240 across 199 pictures. Of the original 200, 86 were reflected by the geometry rule. Five overlap the paired comparison. Of 119 Holdout2 images, 115 were reflected. These are development results. No result here represents end-to-end video scoring, mobile latency, an unbiased hidden-tip benchmark or a blind evaluation.

## New V4 labels

All 2,456 images from the previous review queue have reviewed labels, with 3,191 contacts, 775 clear labels and 64 close pairs. Of 2,519 new JPEGs, 35 duplicates and 28 unsettled frames remain excluded. Of the reviewed images, 1,150 have geometry suggesting the opposite side.

Four photos warrant a closer look. Two in Training281226-1 have a fourth mark near (655, 691) outside the board. One in Training281226-2 has a mark near (791, 126) on the hand. One in Training281226-2 repeats a D3 correction center exactly. These are excluded from the checked reserve without changing any source label. The optional local `models/backend_audit/check-four.cmd` opens only those four for review. The new `v4/reserve_checked.jsonl` contains 2,452 images and 3,179 contacts. It is separate from the unchanged 19,588-image historical training manifest. The index includes all 136 clips and 78 linked photos in this checked reserve.

For retraining, split whole games before assigning any labels to training, including adjacent views, duplicate shots and overlapping bursts. These analyzed games are development evidence. Save fresh complete games for the final blind evaluation. Do not infer hidden point length from a score or count multiple frames as independent throws.

## Handover correction after labeling

The new labels raise the number of occupied photos tagged `empty` from 17 to 23 in the latest batch, after joining identical copies by pixels. Five of these were originally categorized as obscured. Auto 7 had eight, including 13:49:30 while the hand was visible. The guard blocked all eight in the isolated JPEG check. One extra occupied image at 14:08:36 in the Auto 6 collection session had been counted as clear. A point about 180 mm from the bull was near the upper camera boundary with most of the dart cropped away. Neither color order found it. The isolated visual check accepted it.

The revised comparison blocked 21 of 22 evaluable occupied frames and all eight other obscured frames. It passed all 221 evaluable clear frames in this batch. Two clear references and three missing comparisons were excluded. The real-video pair results stayed unchanged. The earlier guard remains unchanged in this trial to isolate the detector change. Maintain some margin above the outer ring while testing. A retained dart cropped at the edge remains a known risk.

## Phone test

Use `models/personal_v1_155565962/open-darts-personal-rgb-debug.apk` after saving the verified-pull logs. It updates the same debug app. SHA-256 `7862dbf40ca3b9f11f6c6a4ba47e2f397926d3569c7607c19827037a49b2b524`, 109,879,670 bytes. The v2 signature matches the prior APK. Offline tests passed, 373 core and 233 Android JVM tests plus 38 Python tests. No physical phone was connected.

Select Auto 5 with GPU and camera photos on. Leave Higher GPU precision, accuracy-first, close-pair zoom, far-miss and sequence capture off to compare with the previous trial. Check the Personal RGB message in Settings. Start with an empty board in view. Test both sides and point lengths. Pause after removing two darts, then remove the last dart. Verify a single player change and the next throw. Preserve the matching `dartnet_log.txt` and original PNG and JPEG files together. Inspect the `Personal RGB parity` line and the actual backend before comparing speed. An accepted first frame still needs confirmation against the rest of the phone probes.

## Reproduction

Run in the existing export environment from the repository root. The script refuses to overwrite a different model. Use a fresh output directory for a new checkpoint. The original model hash starts with `86580a2475fb` and the folded model with `7c54ffc7569f`. Keep both assets and all generated results private.

```powershell
$p = ".\.venv-export\Scripts\python.exe"
$work = "models/backend_audit"
$frames = "Screenshots/Training-auto-5-plus"
$assets = "app/src/debug/assets"
$rgb = "$assets/personal_rgb.tflite"
& $p -B training/fold_personal_rgb.py "$assets/dartnet_personal.tflite" $rgb
& $p -B training/audit_inference.py $frames --candidate $rgb --out "$work/frames.jsonl"
& $p -B training/prepare_v4.py --out "$work/v4"
& $p -B training/audit_v4.py --out "$work/v4"
& $p -B training/sequence_v4.py --out "$work/v4" --root $frames
& $p -B training/check_personal_colors.py "$work/v4/photos.jsonl" $rgb --source reserve --per-source 20 --out "$work/reviewed-sample.jsonl"
& $p -B training/check_personal_colors.py "$work/v4/photos.jsonl" $rgb --probes $frames --out "$work/paired-final.jsonl" --viewer "$work/paired-review.html"
& $p -B training/check_personal_colors.py "$work/v4/photos.jsonl" $rgb --source Holdout2
```

For the new phone session use the matching `personal_rgb.tflite` with `training/replay_auto3.py --personal`. Retain the single-pass inputs and compare both raw and decoded results. Rebuild the index in another private folder if any labels change.
