# Auto 5 phone trial and Auto 3 / 4 review

## Try the handover first

Use the signed debug APK in `models/personal_v1_155565962/open-darts-auto5-debug.apk`. Auto 2 remains the stable rollback. Select **Settings > Detection passes > Auto 5** and start a new game. Keep GPU on and higher GPU precision, accuracy-first, close-pair zoom and far-miss off. Enable Save camera photos for diagnostic captures. Auto 5 uses Personal and both existing ShaftNet sizes. Accuracy-first disables the shaft path.

1. With two human players, pull all three darts together and walk back normally. Repeat with a slow partial pull and a hand blocking the camera. Check that the player switches once the board clears, never while a dart remains. Note times for any stale player, early switch or "Extra dart" message.
2. Repeat on the other camera side. Include the white patterned short points, longer points, adjacent darts and wire shots. Move the phone with darts still embedded and check for a false clear, duplicate or wrong score.
3. Save the original JPGs, diagnostic PNGs and a copy of dartnet_log.txt for the game interval. Record unrecognized throws and the actual scores when possible. Keep any precision-on trial separate. No phone attached during development. Live handover time and scoring performance remain to be measured.

## Phone observations on 28 December 2026

| Local session | Auto 3 | Auto 4 |
|---|---:|---:|
| Log interval | 23:06:39 to 23:20:53 | 23:23:00 to 23:35:54 |
| JPEGs / diagnostic PNGs | 204 / 40 | 200 / 40 |
| Correction photos (added / changed / removed) | 10 (3 / 4 / 3) | 8 (4 / 2 / 2) |
| Score callbacks | 124 | 117 |
| First detection to callback, median / P90 | 659 / 1195 ms | 614 / 1191 ms |
| Callbacks over 1 s | 28 | 24 |
| Scoring frames, direct / reflected | 69 / 55 | 59 / 55 |
| Warp median, scoring frames | 17 ms | 167.5 ms |
| Scoring frames rebuilding a map | 17 / 124 | 67 / 114 |
| Longest shared absence of all three old marks, fresh looks | 3 | 16 |

Callbacks can include multiple scores in a frame. Timing starts at first detection and excludes any delay before that. Corrections and callback counts cannot establish accuracy. Auto 4's additions were a Miss, S1, S15 and T3. The changes were S8 to S11 and T9 to T12. D8 and S5 were removed. Both orientations were active. The logs do not establish which errors were caused by short points.

Auto 4 recorded 175 interruptions. Three runs reached 16 consecutive fresh misses for all three old tracks at 23:25:15 to 23:25:22, 23:26:39 to 23:26:47 and 23:34:45 to 23:34:54. During each run a new mark appeared while three old tracks remained. These are whole-second log bounds. Auto 4 did not record the exact physical removal time or dialog.

An interrupted optical track forced a rescan, discarding the hand and image evidence needed to clear a visit quickly. With no evidence the fallback was 16 misses. When removal and a new throw coincided, the tracker could also report a nonzero remaining count and the game needed zero to pass the turn.

## Changes scoped to Auto 5

* Preserve hand and removal history across a video interruption. Clear tentative throws and reacquire calibration. A real pose shift invalidates the old raw image. Prioritize fresh looks during a pull. With all scored darts gone and supporting change or hand evidence, two calm fresh aligned blanks can clear. Following an interruption with at least two scored darts, three such blanks can suffice without hand evidence. A distinct confirmed arrival after two blanks can also complete that changeover. Cached looks and calibration loss cannot establish emptiness. A lone dropout still has a conservative fallback.
* Send the empty-board event before any new throw in the same frame. Keep the existing extra-dart warning. Log first blank, tracker clear and game callback with player indices. If a score editor is open the actual switch waits for it to close.
* Reuse the board projection buffers and use fixed-point interpolation across short spans. Auto 4 took 223 ms median for warps with a map rebuild and 18 ms without. A local JDK 17 microbenchmark of map construction alone (640 output, ten transforms, 50 warmup and 100 measured iterations per path) went from 12.5 ms median to 2.6 ms. Device results may differ.
* Use a 160-pixel ShaftNet crop for an isolated new Personal tip near a wire or with lower confidence. Keep Personal unless two fresh observations agree on a different well-supported score with visible shaft change and a displacement of 6 to 12 mm along the shaft, at most 3 mm across it. Remember both positions to avoid counting the barrel again. Strong agreement can accelerate a weaker Personal reading. When Personal sees no new tip the 640-pixel search is still available, with local confirmation.
* Auto 4 made 357 shaft calls (median 98 ms, P90 192 ms), six eligible proposals and one logged recovery, S1. Its correctness is unknown. A separate Auto 5 precision option requests higher precision for Personal on GPU. At a 0.35 cutoff and 5-pixel matching radius, 18/40 Auto 3 and 6/40 Auto 4 selected probes had a phone tip absent in desktop CPU replay. The reverse counts were 15 and 2. These selected probes cannot identify the cause or the more accurate backend. Leave precision off for the first trial.

## Paired development replay

| Correct outcome | Auto 4 | Auto 5 |
|---|---:|---:|
| Original contact | 162/165 | 162/165 |
| Artificially masked contact | 117/165 | 145/165 |
| Masked, reflected input subset | 31/42 | 38/42 |
| Simulated deeper insertion | 155/165 | 155/165 |
| No score on steady or removal pair | 215/217 | 215/217 |

The 712 cases use older reviewed validation and test images. The 42 reflected examples are included in the 165. Personal outputs were held constant per case. Desktop CPU inference supplied the requested shaft outputs to the Kotlin video and tracker code. The harness supplies known old dart coordinates and repeats the same after-image up to three times. Thresholds were informed by this replay, including a correct S20 that flipped to S5 with a more permissive threshold. This measures development behavior under synthetic conditions. There is no independent live accuracy estimate. Neither new phone session was used to train or construct this replay.

All 28 score changes fixed masked cases. Both versions missed five masked throws entirely and produced two false scores on negative pairs. Five cases scored one observation earlier, 24 needed one more observation for correction. The 640-pixel calls fell from 63 to 56 and Auto 5 added 424 local calls. Desktop inference medians were 32.9 ms full and 2.6 ms local. Verify actual latency on the phone.

## Reproduction from the project root

Use JDK 17, the local debug assets, Python export environment and private dataset. Use a new empty output path for the cache. To evaluate the next phone session, pass the folder holding its single session log and original captures to the audit. It reports callback time from the first observed blank and flags deferred editor handovers.

```powershell
$env:JAVA_HOME="$env:USERPROFILE\.jdks\corretto-17.0.21.1"
$p=".\.venv-export\Scripts\python.exe"
$s="models/shaft_dev"
.\gradlew.bat :core:jvmTest :app:testDebugUnitTest :app:assembleDebug --offline --console=plain '-Dreplay.mode=none'
& $p -B training/audit_auto_visits.py Screenshots/Training-auto3 Screenshots/Training-auto4
& $p -B training/replay_auto3.py Screenshots/Training-auto4 --shaft
& $p -B training/prepare_auto5.py "$s/data" "$s/auto5cache"
$std=(Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib" -Recurse -Filter 'kotlin-stdlib-2.2.21.jar' | Select-Object -First 1 -ExpandProperty FullName)
& $p -B training/eval_auto5.py "$s/auto5cache" --java "$env:JAVA_HOME\bin\java.exe" --classpath "$std;app/build/tmp/kotlin-classes/debug;core/build/libs/core-jvm.jar" --out "$s/results5apk.jsonl"
```

Local verification passed 361 core JVM tests and 208 Android JVM tests with zero skips. APK v2 signature matches Auto 4's certificate. Verified all five model assets against the local files, checked Auto 5 code in DEX and checked archived Auto 2, 3 and 4 hashes. Auto 5 SHA-256 is `7e365008878ecc9d8782e587cb4eb74860f50a5765a706dcdd760fec15e8b2dd`.
