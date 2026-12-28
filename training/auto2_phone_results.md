# Auto 2 phone results, 28 December 2026

Keep Auto 2 as the baseline and preserve this session for evaluation. The phone ran Personal on GPU with Auto enabled, standard confirmation, zoom and far passes off. The log shows one continuous tracker session. We inferred the four game boundaries from the finishing doubles, pauses, camera side and visible flight changes. The owner identified the white patterned flights as short points.

| Game | Side | Points | Score callbacks | Saved edits | Median ms | P90 ms |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| 1 | Original | Long | 23 | 1 | 668 | 982 |
| 2 | Original | Short | 35 | 3 | 622 | 965 |
| 3 | Opposite | Short | 30 | 1 | 584 | 1,003 |
| 4 | Opposite | Long | 28 | 0 | 449 | 1,213 |
| Overall | Both | Both | 116 | 5 | 601 | 1,023 |

The log contained 116 confirmations and the same sequence of 116 callbacks. Two confirmations shared a scoring frame. Callbacks include misses, potential duplicates and scores the user later removed. Photos include repeats and five explicit edits. These records cannot establish a percentage of throws scored correctly. An edit that removes a score can also reflect an incorrect location for a real dart.

The earlier regular Auto session had 39 callbacks, eight saved edits and a median of 676 ms with P90 of 1,618 ms. Callbacks taking over a second fell from 11 of 39 to 12 of 116. The games differed. Timing starts at first detection and excludes any wait before detection. On Auto 2, 43 of 115 scoring frames reused calibration. Their median processing time was 310 ms, compared with 494 ms for the 68 tracking frames. Four frames reported a moved board. These are frame costs, separate from callback latency.

## Camera side

All 81 timed photos from the original side used direct inference. All 84 on the opposite side used mirroring. The five edit photos had no timing. No calibration lock failure was logged between the first and last callback. In an independent replay with the recorded poses, reflecting the 85 opposite-side photos raised the number of marks at confidence 0.35 or above from 72 to 112. Blindly reflecting the other 85 reduced marks from 110 to 65. Counts include repeated appearances. Keep conditional mirroring.

Optical tracking between the 170 sparse images followed 163 pairs directly, recovered four and rejected two at the side change. These counts do not measure physical swing accuracy. The reference for each pair used the previous image's recorded pose.

## What the five edits show

- **D1 removed.** A weak mark near a previously recorded miss wavered across seven sightings, with 6.3 mm spread and a 3,140 ms callback. The photos show a new dart in the 5 area. Both temporal replay and fresh single-frame replay found S5. Investigate competing marks and how an old candidate can occupy the third slot.
- **T6 changed to S6.** The app initially scored T6 and later issued another S6 callback near the original point. Fresh Kotlin replay found S6 in that location in four consecutive JPEGs. Investigate when a temporarily lost tip is counted again.
- **S12 removed.** S5 and S12 appeared together on the same initial look. Fresh replay found S5 without a second strong S12. Check for two marks on one barrel while preserving genuine close pairs.
- **S13 changed to S4.** The live mark was about 0.46 mm from the sector boundary. Fresh single-frame replay repeated S13. The temporal model estimated S4 with both recorded and tracked poses. This is a useful candidate for a second opinion near a wire.
- **S14 added.** The phone logged four fresh marks around the same point over six seconds, with confidence 0.41 to 0.58. It never confirmed that location. Fresh replay found S14 at about 0.78 in three images. The log lacks continuous frame data and cannot distinguish every reason a candidate was dropped.

The desktop comparison used the Kotlin detector, the same Personal weights, a fresh warp from recorded corners, a desktop CPU runtime and saved JPEGs. Live inference used GPU, uncompressed images and sometimes reused a warp. The comparison cannot identify the cause of the discrepancy. Correction coordinates are score-area centres and should never be used as reviewed tip labels.

## Recommended next test

Capture the exact flattened RGB input for selected disputed detections in a debug build, together with the actual warp, orientation, fresh or cached status, raw marks, and why the tracker kept or dropped each candidate. Keep a short sequence around each correction. Compare identical inputs on GPU and CPU offline, then evaluate changes in observation-only mode. Start with missed isolated candidates, duplicate marks and disputed near-wire scores. Require a regression check on true close pairs, false arrivals and callback times. Keep Personal and current scoring as the control.

## Reproduce the phone summary

From the repository root in PowerShell, set the session folder and pass the local times. The final time is exclusive.

```powershell
$session = "Screenshots/Training281226-3"
python training/audit_auto_games.py "$session/dartnet_log (1).txt" "$session/Training" 2026-12-28 17:24:14 17:27:00 17:30:00 17:33:00 17:35:22
python training/audit_camera_side.py "$session/Training" --model app/src/debug/assets/dartnet_personal.tflite
python training/test_audit_auto_games.py
```
