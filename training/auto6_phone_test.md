# Auto 6 phone trial

Select **Settings > Detection passes > Auto 6** and start a new game. Keep GPU on, higher precision off, accuracy-first off, close-pair zoom off and far-miss off. Enable Save camera photos for diagnostic PNGs. Finish and save the Auto 5 session separately first. Auto 2 remains the stable rollback.

The local build is `models/personal_v1_155565962/open-darts-auto6-debug.apk` (SHA-256 `c9552495879d34dd86b274f0c1a29356b0c94987365cbbcd579d2df9ee207b8b`). Verified the APK v2 signature against the Auto 5 certificate, all five model files and the unchanged Auto 2 to 5 archives. The full suite passed 361 core JVM tests and 215 Android JVM tests with zero skips.

## What to check on the phone

1. Start on the opposite camera side with the white patterned short points. Include isolated throws, darts almost touching and a few at the edge of a double. Repeat from the other side and include long points.
2. Play with two people. Pull darts one by one and all at once. Check that the player switches once and that the next throw counts for the right person. Move the phone with darts embedded. Watch for duplicates or premature clears.
3. Save the original JPEGs, auto6 PNGs and a copy of dartnet_log.txt for the game interval. Record the time and true score of a completely missed throw. The game cannot reliably annotate something it never detected. Include noticeably slow turns too.

## Changes

Auto 6 adds a search for a new shaft even when Personal sees no new tip. It samples a four-pixel grid, rejects brightness differences explained by a two-pixel shift of the previous image and groups the remaining changes. Camera side determines which end to search. Motion only positions a 160-pixel crop. Scoring still requires the shaft model, changed pixels along its axis, two consistent fresh views and the normal tracker checks.

The whole-board search can still handle ambiguous clusters or the wrong shaft direction. Weak local estimates require a second, reflected inference. Near-wire score corrections can also use this check. Reflection reverses both time channels spatially and maps the contact and shaft direction back to the board. A second Personal mark near an old tip can clear the static confirmation delay with two matching shaft-supported sightings while the old mark remains accounted for.

Auto 6 inherits Auto 5's turn handling. The session header includes `auto6=true`. Shared diagnostics retain the `auto4 shaft`, `auto5 crop` and `auto5 pull callback` prefixes. New local searches log `auto6 local`. No retraining or model changes.

## Development replay

Same 712 cases for both modes. Normal replay used the same desktop Personal outputs in both versions. The forced dropout replay supplied only the known old positions, removing all evidence of the new tip from Personal. In each cell below, the three numbers are **correct / undetected / other**. Other includes an incorrect score or multiple events.

| Condition | Cases | Auto 5 | Auto 6 |
|---|---:|---:|---:|
| Original | 165 | 162 / 2 / 1 | 163 / 1 / 1 |
| Tip masked | 165 | 145 / 5 / 15 | 155 / 3 / 7 |
| Masked, reflected subset | 43 | 38 / 0 / 5 | 42 / 0 / 1 |
| Simulated deeper insertion | 165 | 155 / 3 / 7 | 155 / 3 / 7 |
| Original, forced dropout | 165 | 93 / 70 / 2 | 103 / 60 / 2 |
| Masked, forced dropout | 165 | 90 / 74 / 1 | 100 / 65 / 0 |
| Masked, reflected subset, forced dropout | 43 | 24 / 19 / 0 | 25 / 18 / 0 |
| Deeper, forced dropout | 165 | 82 / 79 / 4 | 92 / 70 / 3 |

* Both modes produced two false scores on 217 negative pairs in normal replay, zero under forced dropout. Both produced zero scores on 382 still boards with a simulated two-pixel shift in each axis and an eight-level exposure increase.
* Normal replay recovered a previously unscored T18 in original and masked form and a masked S11. The masked S6, D8 and a dart outside the doubles ring remained undetected. In forced dropout one deeper example gained a wrong S1 in place of no score for S20. Overall the forced dropout run went from 265 to 295 correct across 495 positive cases, with seven versus five wrong and 223 versus 195 unscored.
* The 43 reflected inputs are a subset identified by board geometry. The earlier Auto 5 note understated the denominator by one. The new bridge preserves the canonical camera frame separately from reflected inputs and sends the Kotlin crop bytes to the model. All 712 Auto 5 scores and confirmation frame numbers matched the earlier normal replay.
* Normal replay requested 56 versus 22 full-board ShaftNet passes and 424 versus 553 local passes. Six previously scored cases took an extra observation for correction. Forced dropout requested 494 versus 330 full passes and 272 versus 834 local passes. These are counts of inference requests. End-to-end speed needs a phone test.

These are older reviewed development images, with repeated static after-frames, known prior positions and synthetic variants of the same throws. Results informed the gates. The shift test simulates residual misalignment after calibration. It cannot measure camera swing during actual throws. No Auto 5 phone data was used.

## Reproduction

Use the local assets and private cache described in [Auto 5 phone trial](auto5_phone_test.md). From the repository root in PowerShell with JDK 17 selected, run the following.

```powershell
$p=".\.venv-export\Scripts\python.exe"
$s="models/shaft_dev"
.\gradlew.bat :core:jvmTest :app:testDebugUnitTest :app:assembleDebug --offline --console=plain '-Dreplay.mode=none'
$std=(Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib" -Recurse -Filter 'kotlin-stdlib-2.2.21.jar' | Select-Object -First 1 -ExpandProperty FullName)
$cp="$std;app/build/tmp/kotlin-classes/debug;core/build/libs/core-jvm.jar"
& $p -B training/eval_auto5.py "$s/auto5cache" --java "$env:JAVA_HOME\bin\java.exe" --classpath $cp --auto6 --out "$s/pair6d.jsonl"
& $p -B training/eval_auto5.py "$s/auto5cache" --java "$env:JAVA_HOME\bin\java.exe" --classpath $cp --auto6 --dropout --out "$s/drop6d.jsonl"
& $p -B training/eval_auto5.py "$s/auto5cache" --java "$env:JAVA_HOME\bin\java.exe" --classpath $cp --auto6 --idle-shift --out "$s/idle6d.jsonl"
```

For a new phone session use `training/audit_auto_visits.py FOLDER` with a single trimmed session log and original captures, then `training/replay_auto3.py FOLDER --shaft`. Evaluate both completely missed throws and changed scores, first blank to handover time and median / P90 first detection to score callback.
