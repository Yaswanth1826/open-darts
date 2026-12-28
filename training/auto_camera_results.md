# Auto 2 camera investigation, 28 December 2026

## What the phone saw

The earlier Auto build required a projected left to right board radius ratio over 1.20 to mirror the flattened crop. The first opposite-side Auto block ranged from 1.048 to 1.138. All 104 timed Auto photos, including 24 from that block, reported no reflection. There were 380 JPEGs across all modes, including 12 corrections without timings. The correction coordinates are scoring-area centres. They cannot establish actual tip positions.

In the regular Auto session the median frame took 509 ms, including 202 ms for board localization and 175 ms for dart inference. The log measures callback latency from the first detected frame and omits the time until a dart is first seen. Both sessions used the GPU with zoom and far passes off. The games, views and throws differed.

| Previous build | Callbacks | Median ms | P90 ms |
| --- | ---: | ---: | ---: |
| Auto | 39 | 676 | 1618 |
| Auto with accuracy-first | 16 | 1458 | 2093 |

## What changed in Auto

- Mirror the flat crop above 1.04 and stay mirrored until the ratio reaches 1.02 or lower. Use independent BoardNet coordinates to preserve wedge names. The debug status shows **Auto mirrored**.
- After agreeing board fits, check high-contrast edges in all quadrants against the last real measurement. Skip up to two BoardNet runs when these edges agree. A failed check immediately runs localization. This shortcut only affects calibration.
- Allow a pending, isolated, on-board hit to survive a single missing inference while the impact remains visible. Require another fresh reading within 3 mm and 1200 ms of the last sighting. The gap adds no sightings. This targets a double 20 in the log that disappeared between two nearby readings. The regression test simulates that pattern.

The weights are unchanged. Standard, Personal and Compare remain available. No Auto 2 device timing yet.

## Detection tests on the new photos

Each row counts detector outputs with confidence at least 0.35. The desktop Kotlin replay ran Personal on both orientations selected for comparison with zoom and far disabled. Sparse images omit intervening camera frames and include repeated views of the same darts. Mark counts measure detector output volume. They cannot establish recall, precision or delivered scores.

| Test | Images | Direct | Side-aware |
| --- | ---: | ---: | ---: |
| Kotlin with saved pose, opposite side | 29 | 18 | 41 |
| Kotlin with live BoardCalibrator, opposite side | 29 | 20 | 41 |
| Kotlin with live BoardCalibrator, familiar side | 84 | 106 | 106 |

The live calibration replay used all 113 Auto images in order. It recalculated the board pose or reused it on a stationary frame, and selected reflection on all 29 opposite-side images. All 84 familiar-side outputs matched. The comparison used fresh individual detector calls without temporal scoring. Visual review suggests about 49 dart appearances on the 29 images. With saved poses the new path still had a combined count deficit of nine and a surplus of one. One corrected photo went from zero strong marks to the three expected singles, 3, 1 and 2. A separate set of 13 previously labelled moderate-angle images scored 26 of 27 correctly in both paths, with one miss and no extras.

An independent OpenCV check used each saved pose and tried both orientations on every image, including other modes. The 193 opposite-side images went from 133 to 229 strong marks with reflection. Blind reflection on the other 187 reduced marks from 227 to 121. The new thresholds were chosen using this session. Measure generalization on another session.

The stationary-board check found enough edges on 377 of 380 photos. It accepted 62 of 379 adjacent photo pairs and rejected all tested 1, 2, 4 and 8 pixel shifts along either axis. These are synthetic translations. Physical camera movement and phone latency still require testing.

## Hidden contacts

The validation set supplied 120 pairs with a single added dart and 160 steady or retrieval pairs. In a 640-pixel square board view, replace a disk around the labelled contact with pixels from the previous view. Use the strongest Personal mark more than 5 mm from previously labelled darts. This gives the detector the prior positions and a registered board, can exclude very close new darts, and introduces an artificial edge. The radius is a stress parameter. It does not represent a measured point length.

| Radius in pixels | Correct | Wrong | Wrong with confidence at least 0.75 | Missed | Median error on detected tips in mm |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 0 | 118 | 0 | 0 | 2 | 0.69 |
| 5 | 111 | 7 | 7 | 2 | 3.17 |
| 10 | 82 | 31 | 29 | 7 | 6.08 |
| 16 | 66 | 45 | 34 | 9 | 9.64 |

Reducing the cutoff from 0.35 to 0.08 changed the 10-pixel result from 82 to 84 correct. Wrong scores stayed at 31. False arrivals on negative pairs rose from five to seven. The main challenge is estimating the point of entry when the visible dart ends away from it.

The experimental two-frame ContactNet used 1,800 training pairs and four CPU epochs. It got 35 of 120 arrivals correct, 72 wrong, missed 13 and produced 55 false arrivals on the 160 negatives. Keep it offline. Optical flow from a labelled reference over the same 280 validation pairs accepted 279 original and 277 synthetically moved pairs. The 90th percentile maximum corner error was 2.11 and 2.15 mm respectively, with nine accepted errors above 3 mm in each set. It also remains offline.

## Reproduce the offline diagnostics

Run from the repository root with access to the private inputs. The first command runs the OpenCV comparison. The Kotlin frame replay used a separate local harness. The second runs the validation stress test.

```powershell
python training/audit_camera_side.py Screenshots/SESSION/Training --model app/src/debug/assets/dartnet_personal.tflite
python training/eval_contact_mask.py --archive training/my_photos_all.zip
python training/test_contact.py
```

## Next experiment

Keep Personal as the first pass. Use the newly changed dart region from registered before and after frames to estimate the shaft direction and refine the predicted contact in a small crop. Include uncertain or absent first-pass marks when selecting these regions. Judge the result on real reviewed short and long points from both sides, including hidden tips, close pairs, retrievals and board motion. Track wrong scores separately from misses and extras. Keep whole sessions out of training for comparison, and record wall time from impact to score on the phone.
