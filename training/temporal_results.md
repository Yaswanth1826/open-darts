# Temporal dart detection and camera motion, 28 December 2026

## Decision

Keep Auto 2 unchanged for the phone test. The new offline prototype can find a dart from its changed shaft when a single frame hides the contact. It can also move an accurate mark across a wire. Keep that disagreement visible in diagnostics until real hidden contacts and continuous throws have been reviewed.

## How the experiment works

ShaftNet reads two registered greyscale views. Cells near the apparent tip and cells along the changed barrel each predict a displacement to the point of entry. The decoder groups agreeing votes before averaging and estimates the direction from the contact toward the barrel. Support is a sum of local weights, not a probability. One pair can yield at most one arrival.

The training archive provided 17,014 eligible training pairs including 8,891 single arrivals, with no common frame filenames between training and validation. The first run used eight epochs of 8,000 sampled crops. A second run continued for seven epochs, adding 1,719 challenging negative crops from 2,400 training pairs with no arrival. The final run continued for five epochs with variation in insertion depth. No new phone captures or test frames entered training. The model has 58,094 parameters and all three runs used CPU.

Two stress inputs test different physical assumptions. A 10-pixel mask replaces the neighbourhood of the contact with earlier board pixels. Deeper insertion instead moves changed foreground ten pixels down an estimated shaft toward a fixed entry point. The second transform is a rough approximation. It can include shadows and background pixels. For both, the label helps create the test image but never enters model inference. Neither measures real short-point accuracy.

With the same standalone support cutoff of eight, adding variable insertion training improved the deeper simulation from 78 to 99 correct of 120. It also raised false arrivals from 10 to 22 of 160 negative pairs. Running this model by itself is unsuitable for automatic scoring.

## Paired scoring

The combined experiment checks that a candidate is new relative to the same previous dart positions used by Personal. It can propose a missing dart when temporal support reaches 12. It can move a Personal estimate when the estimated shaft points toward that mark, with 4 to 15 mm separation along the barrel, at most 3 mm transverse error and support of at least 10. See `select` in `eval_shaft_fusion.py`. The experiment has access to previous labelled positions and aligned boards. It does not measure a live game. The camera-side test uses the recorded geometry to select reflection for Personal.

| Split and input | Arrivals | Personal correct / wrong / missed | Combined correct / wrong / missed |
| --- | ---: | --- | --- |
| Validation, original | 120 | 118 / 0 / 2 | 119 / 0 / 1 |
| Validation, masked | 120 | 82 / 31 / 7 | 113 / 5 / 2 |
| Validation, deeper | 120 | 111 / 5 / 4 | 113 / 5 / 2 |
| Opposite-side set, original | 45 | 44 / 1 / 0 | 43 / 2 / 0 |
| Opposite-side set, masked | 45 | 32 / 12 / 1 | 44 / 0 / 1 |
| Opposite-side set, deeper | 45 | 43 / 1 / 1 | 43 / 1 / 1 |

The original and masked comparison reused the same Personal outputs across temporal checkpoints. Both methods gave five false arrivals per 160 unchanged or removal pairs on validation and zero per 57 on the opposite-side set. The test set was inspected during development. A fresh session is needed to evaluate generalization.

One phone example shows the remaining risk. On an opposite-side single 3 near the 19 wire, the temporal estimate alone was single 19. Combining it with Personal retained single 3 under optical tracking, but changed it to 19 with the saved calibration. The source photos are sparse, and adjacent images can include multiple arrivals. The user correction identifies a segment and provides no exact contact coordinate.

## Camera motion

The tracker starts from a trusted reference and follows features in both directions. If direct flow fails, it matches ORB descriptors, estimates translation, rotation and scale, undoes roll, then refines a perspective fit. The resulting pose has to pass checks on coverage, orientation, exposure and agreement with the reference board. A rejected frame yields no temporal score. A live implementation would need independent board localization for reacquisition.

The synthetic swing adds alternating 10 degree rotation, 12 percent horizontal displacement and a scale factor of 0.95 to the second raw photograph. Only the initial labelled pose is supplied to the tracker. Error is the largest of the four corner errors per accepted pair.

| Raw pair set | Original flow accepted | Revised accepted | Revised P90 error | Revised above 3 mm |
| --- | ---: | ---: | ---: | ---: |
| Validation | 279 / 280 | 280 / 280 | 2.10 mm | 9 |
| Validation with added swing | 0 / 280 | 280 / 280 | 2.11 mm | 9 |
| Opposite side | 101 / 102 | 99 / 102 | 1.71 mm | 3 |
| Opposite side with added swing | 0 / 102 | 99 / 102 | 1.72 mm | 3 |

The stricter verification rejected two more unmodified opposite-side pairs than the original flow. Across 112 consecutive pairs in the recent Auto phone photos, 106 tracked directly, four used recovery and two lost the board around the camera-side change. Those photos have no reviewed corner truth. Recovery counts alone cannot establish scoring accuracy. Replaying a transformed still cannot reproduce motion blur, changing perspective, parallax or rolling shutter.

## Timing

In a desktop PyTorch test with three CPU threads, batch size one and warm-up, a 640-pixel board took a median 22.22 ms and P90 29.31 ms over 400 inferences. With a 160-pixel crop on 236 Personal candidates, the median was 4.90 ms and P90 9.80 ms. The remaining 164 cases still used a full board. The paired score counts on originals, masks and negatives were unchanged. The benchmark excludes camera capture, tracking, Personal inference and score confirmation. It does not measure phone latency. The combined architecture still requires one Personal inference and extra temporal work.

## Reproduction from the repository root

Use the local Python environment with OpenCV, PyTorch and LiteRT. Choose unused output directories and files. Only the training scripts need the original training split.

```powershell
$work = "models/shaft_repeat"
python training/shaft_data.py --out "$work/data" --include-test
python training/train_shaft.py "$work/data" --output "$work/v1"
python training/mine_shaft.py "$work/v1/epoch-8.pt" --output "$work/hard.npy"
python training/train_shaft.py "$work/data" --init "$work/v1/epoch-8.pt" --hard "$work/hard.npy" --epochs 7 --output "$work/v2"
python training/train_shaft.py "$work/data" --init "$work/v2/epoch-7.pt" --hard "$work/hard.npy" --epochs 5 --variable-depth --output "$work/v3"
$net = "$work/v3/epoch-5.pt"
python training/eval_shaft_depth.py "$work/data" $net --out "$work/depth.json"
python training/eval_shaft_fusion.py $net --out "$work/combined.json"
python training/eval_shaft_fusion.py $net --split test --side-aware --out "$work/opposite.json"
python training/eval_shaft_fusion.py $net --depth-only --out "$work/deeper.json"
python training/eval_shaft_fusion.py $net --depth-only --split test --side-aware --out "$work/deeper-opposite.json"
python training/benchmark_shaft.py "$work/data" $net "$work/combined.json" --out "$work/bench.json"
python training/eval_swing.py "$work/data/val.json" --out "$work/flow"
python training/eval_swing.py "$work/data/test.json" --root Screenshots/Holdout2 --out "$work/flow-opposite"
python training/eval_shaft.py "$work/flow/swing" $net --original-only --out "$work/moving.json"
python training/replay_shaft.py Screenshots/SESSION/Training $net --out "$work/phone.json"
python -m unittest discover -s training -p 'test_*t.py'
```
