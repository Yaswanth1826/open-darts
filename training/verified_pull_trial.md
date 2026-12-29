# Player handover and detection review, 29 December 2026

Updated after manual labeling. See [the Personal RGB follow-up](personal_rgb_trial.md) for the latest APK and the corrected color-order results.

**Original trial decision.** Withdraw the archived Auto 7 trial from normal play. Keep Auto 2 as the rollback. For the next short check select Auto 5 in the verified-pull APK. Auto 5 had the shortest logged scoring delays of the three main runs and fewer visibly occupied clears. Auto 6 remains a candidate for missed darts. None is validated for release.

## What went wrong

The new batch contains 1,241 camera JPEGs, 290 lossless inference inputs, five phone logs and 136 sequence archives. The user's manual labels identify 23 of the 256 JPEGs tagged as empty with at least one dart remaining. My initial count was 17. Five of the additional images also contained hands and I had counted one cropped rim dart as a clear. Eight more showed an obscured board. The remaining 225 appeared clear. Identical images with different camera tags were joined by decoded pixels.

| Phone run | Photos tagged empty | Darts visible | Hand obscures view | Apparently clear |
|---|---:|---:|---:|---:|
| Auto 5 | 54 | 3 | 4 | 47 |
| Auto 6 | 60 | 6 | 1 | 53 |
| Auto 7 | 61 | 8 | 3 | 50 |
| Collection without clips, mixed Auto 3 and 6 | 49 | 2 | 0 | 47 |
| Collection with clips, Auto 6 | 32 | 4 | 0 | 28 |

Auto 7 produced 64 removal callbacks. Of eight occupied snapshots, seven coincide with immediate changes of player. The other callback was deferred during an edit. Seven of the images were direct views and one was reflected. The three callbacks without photos remain unclassified.

| Local time | Recorded throws | Blank looks logged | Player change |
|---|---:|---:|---|
| 13:40:00 | 1 | 2 | 0 to 1 |
| 13:41:53 | 2 | 2 | 0 to 1 |
| 13:46:43 | 2 | 2 | 1 to 0 |
| 13:48:04 | 3 | 2 | 0 to 1 |
| 13:48:55 | 1 | 0 | 0 to 1 |
| 13:49:12 | 3 | 0 | Deferred |
| 13:49:30 | 1 | 2 | 0 to 1, hand visible |
| 13:53:08 | 1 | 0 | 1 to 0 |

At 13:41:53 the tracker lost both known contacts on two views 392 ms apart. It cleared the visit even though three darts were visible. The same contacts appeared again about a second later. At 13:48:04 it dropped all three after two views 309 ms apart. At 13:48:55 and 13:53:08 it could both clear the visit and see another dart on the same look. Requiring three recorded scores before handover would still fail on some incidents and would strand genuine short visits.

The old tracker treated a change near a tip as evidence that the dart had vanished. An incoming dart, occlusion or camera shift could also change those pixels. Per-dart expiry could then remove the last track after two misses and bypass the whole-board check. A long run of ordinary misses could also expire every track. A separate shortcut let a video interruption contribute to clearing the board. The game received a zero remaining count and advanced, even on a partly scored visit. The unsafe logic was shared across Auto 5 through 7 and collection mode. The larger impact in Auto 7 is real in these sessions. The sessions cannot isolate a single Auto 7 change as its cause.

## Speed and scoring

The two collection folders are separated by the actual detector recorded in the log. The folder without video switched at about 14:07:30. The scoring times run from first observation to callback in milliseconds. They omit the time from physical impact to the first observation. Counts include any false or repeated scores. Correction photos are grouped by added dart, changed score and deleted dart, in that order. A score of Miss is distinct from a missing detection.

| Run | JPEG / PNG | Timed scores | Median / P90 ms | Over 1 s | Added / changed / deleted | Pulls | Pulls with 1 or 2 scores | Fewer than 2 blanks |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Auto 5 | 259 / 80 | 152 | 486 / 825 | 6 | 6 / 7 / 7 | 54 | 11 | 0 |
| Auto 6 | 288 / 40 | 183 | 619 / 962 | 14 | 4 / 12 / 9 | 62 | 8 | 3 |
| Auto 7 | 292 / 40 | 162 | 652 / 1,061 | 22 | 10 / 13 / 7 | 64 | 23 | 5 |
| Collection, Auto 3 | 86 / 40 | 39 | 737 / 1,705 | 12 | 13 / 2 / 0 | Unlogged | — | — |
| Collection, Auto 6 | 162 / 40 | 101 | 516 / 783 | 1 | 6 / 4 / 3 | 37 | 7 | 2 |
| Collection with video, Auto 6 | 154 / 50 | 71 | 485 / 944 | 4 | 14 / 7 / 2 | 32 | 11 | 1 |

Short visits include real misses, busts and editing. The counts cannot establish accuracy. For callbacks with at least two recorded blanks, the median / P90 from first blank to callback was 708 / 895 ms for Auto 5, 759 / 1,004 for Auto 6 and 749 / 975 for Auto 7. A false blank can start that clock with darts still embedded. Delaying every handover would also slow genuine removals.

The three main logs recorded 1, 4 and 8 shaft recoveries respectively. Auto 7 logged only three weak-hint events and one phase event. There is no basis here to promote a more complicated search. The direct / reflected scoring-frame medians were 398 / 293, 372 / 386 and 372 / 383 ms. Different games, device conditions and correction patterns confound comparisons. The two Auto 6 collection runs demonstrate the variation. The effect of recording on speed remains unresolved.

## The phone and desktop disagree

The Personal CPU replay used the saved lossless 640 × 640 RGB inputs. Re-decoding all 290 saved phone output tensors reproduced the phone's tip lists. Running the same model on the desktop yielded a different set of candidates on 135 frames. At score 0.35 and a five-pixel radius, 120 frames had an unmatched CPU candidate and 68 had an unmatched phone candidate. A frame can appear in both groups. The 142 stored shaft estimates with coordinates reproduced to within 0.001 mm in the crop replay. Agreement measures implementation consistency only.

In five frames the phone had no decoded Personal tip at all while the CPU had a score above 0.85. A dart was visible in all five. At 13:41:53 the Auto 7 diagnostic `auto7-1798544513124.png`, from the next look after the false clearance decision, shows three darts. Phone scores were 0.424 and 0.151. The CPU located three plausible contacts at 0.884, 0.810 and 0.781. Those scores measure confidence. The separate scoring and temporal checks may still recover a weak detection.

The PNGs were deliberately selected difficult frames and the recorder was capped. No true per-dart detection or segment accuracy can be inferred from this sample. Compare the default GPU, Higher GPU precision and CPU on identical inputs on the target device before assigning the discrepancy to precision, preprocessing, or a specific delegate. Keep settings fixed for the initial pull trial. Avoid changing thresholds or training to compensate for an unmeasured runtime difference.

## What changed in the test APK

In Auto 5, 6 and 7 a blank detection triggers a comparison against earlier images of the same board. The tracker keeps small, aligned brightness samples of the clear board and the latest landing. It normalizes reflections, allows small registration errors and adjusts for light changes. A second earlier clear view can help when a hand affected the newer one. A resumed visit without a clear reference has to show local disappearances near all known contacts. A clipped contact or large area outside the camera view blocks confirmation.

A visit can end automatically only after two fresh, stable, calibrated views consistent with removal, spaced 100 to 2,500 ms apart. They must show no active dart detections, held marks or incoming candidates. Interrupted video and lost board registration restart the count. Individual timeouts and replacing a third track can no longer force a handover in these modes. The implementation uses the existing model outputs and image buffers. It adds no network pass or fixed multi-second wait.

The guard can still fail if the reference starts with a missed dart, the last dart is visually subtle, the board moves far enough, or a fresh empty view never arrives before the next throw. If the board is physically empty and the player has not changed, correct the current scores first. Choose **Confirm clear board and end turn** in the game menu. The confirmation closes only that visit. A new score, edit or automatic handover invalidates the dialog. Unrecorded throws count as misses.

## Evidence and limits

* **Snapshot check.** Two of the 256 new images served as initial clear references. Two clear frames and one occupied frame had no usable earlier comparison. On the other 251, the visual check allowed 221 of 221 clear examples and blocked 21 of 22 occupied and eight of eight obscured examples, including all eight occupied Auto 7 cases. At 14:08:36 the check incorrectly accepted an occupied board with most of the remaining dart beyond the top of the frame. On older Auto 3 / 4 material it allowed 73 of 74 clear examples and blocked the four comparable occupied or obscured examples. The earlier Auto 3 clear at 23:08:12 was rejected. Development examples influenced the check and its thresholds.
* **Video check.** All 136 archives were valid Auto 6 captures from three camera sessions. The 2,553 stored frames reduced to 2,320 distinct session and frame pairs, with 502 distinct inference hints. There were 82 linked photos, 55 clips with tracking loss, 12 partial clips and 97 clips without a score hint. A scoreless clip may just show motion. One session used its 96-clip budget from 14:18:07 to 14:21:02 while photos continued through 14:26:05.
* **Timing check.** Eighteen removal photos matched exact archived frames with a preceding inference view. Both images passed for all 15 comparable genuine pulls and both failed for the two occupied events at 14:19:38 and 14:26:49. The remaining clear at 14:26:37 followed a session restart without references. The 15 pairs were 197 to 690 ms apart, median 311 ms. These are historical frame intervals. The new APK has no measured phone latency yet.
* **Method.** The Java bridge runs the production visual comparison. Snapshot replay uses manually selected references and rectified JPEGs. It resets after reviewed clear frames even if the check rejected them. A same-frame landing cannot supply the prior image. Clip pairs use half-resolution luma and recorded poses. This isolates the image comparison and omits the per-contact clipping test and live tracker scheduling. It cannot establish end-to-end handover success.
* **Build.** Offline Gradle core JVM tests, Android debug unit tests and debug assembly passed, 373 + 228 tests, no failures or skips. Thirteen focused Python tests passed. No device was attached. The verified-pull APK has the same v2 signer and all five model files match the archived Auto 7 APK.

## Trial and release decisions

The local APK is `models/personal_v1_155565962/open-darts-verified-pull-debug.apk` (89,597,642 bytes, SHA-256 `3e74c9c38b2c21d41fb8ec07e907127b172cd10f9092ed16980b64c864ff6bd1`). This uses the existing app ID and replaces the installed debug build. Preserve phone logs and captures before updating.

1. Select **Auto 5**, GPU on, Higher GPU precision, zoom, accuracy-first and far-miss off. Save camera photos. Leave sequence capture off for this timing check. Start on an empty board and wait for lock.
2. With two players, try one visit on each side with the short white patterned points. Pause after darts one and two. After the third dart, pass a hand across the board, move the phone slightly, then take out two and leave one visible for a few seconds. The turn must stay with the thrower until that last dart comes out. Repeat with the long points. Check for exactly one switch and a correctly assigned first throw. Stop at any premature switch and preserve the time and log. Avoid a full game until this passes.
3. Track time from the final physical removal to handover in a fresh recording, together with false handovers, stranded visits and next-player score errors. An initial safety check requires zero premature handovers. A few clean visits are insufficient for release. Evaluate independent full games with both sides, point lengths, overlaps, busts, true misses and camera motion. Compare per-dart detection, exact scoring, extra scores, median and P90 timing against the rollback on matched conditions.
4. Only then change one inference setting at a time. Compare higher precision on the same phone, including actual backend and timing. Use the labeled data to measure which tip candidates are real. Retrain a challenger only against a frozen evaluation set.

## Dataset V4 and local tools

The original V4 snapshot before manual labeling admits 1,205 photos for review, excluding 23 duplicates and 13 unsettled captures. The Auto 3, 4 and new folders together have 1,603 queued images. The wider queue has 2,456, with 1,147 estimated opposite views. The current 19,588 training images include just 229 with the corresponding left-side geometry estimate. This imbalance is a concrete reason to prioritize those labels.

Use the local launcher `models/visit_audit/label-auto.cmd` to open the Auto queue. It skips reviewed files and starts unreviewed contacts blank. Check the four corners and mark every actual board contact, including any visible in a photo called empty. Ignore correction centers and avoid guessing a hidden tip from a score. If the contact cannot be located reliably, use X to skip that image. Space saves a verified board, including a genuinely empty board. Keep all bursts from the same visit and their linked frames in one split. Reserve independent complete games before any retraining. The inspected examples belong to development.

The local viewer `models/visit_audit/detector-review.html` reads the original PNGs by relative path. The earlier and current review manifests, logs, screenshots, archives and outputs remain private. Run from the repository root with the export Python environment. The clearance bridge needs JDK 17 and a classpath containing the compiled core JVM jar and Kotlin standard library. The local review JSON lists the folder, photo count, reference images, occupied images, obscured images and optional exclusions. Review all remaining empty tags visually before using this format.

```text
python training/replay_auto3.py Screenshots/Training-auto-5-plus --shaft --jsonl models/visit_audit/compared.jsonl
python training/compare_probes.py models/visit_audit/compared.jsonl --out models/visit_audit/detector-review.html --focus 1798544513124
python training/eval_pulls.py models/visit_audit/review.json --classpath <classpath> --sequences models/visit_audit/v4/sequences.jsonl --out models/visit_audit/decisionsFinal.json
```

Look for `pull check`, `auto5 visit cleared`, `auto5 pull callback` and `manual board clear` in the next log. The auto5 prefix is shared by all three guarded modes.
