# Auto 7 phone trial

Finish and save the Auto 6 phone session separately. Select **Settings > Detection passes > Auto 7** and start a new game. Use GPU on and higher precision, accuracy-first, close-pair zoom and far-miss off. Enable Save camera photos for diagnostic images. Auto 2 remains the stable rollback.

Verified `models/personal_v1_155565962/open-darts-auto7-debug.apk` (SHA-256 `82b754bb7e0cf0907f4a9738c636db50a570008b741855630f523faf02d550d6`). The APK v2 signing certificate matches Auto 6. All five model assets and the archived Auto 2 to 6 hashes were checked. The full suite passed 362 core JVM and 221 Android JVM tests with zero skips.

## Phone checks

* Start on the opposite side with the white patterned short points. Include isolated throws, close pairs and double-ring shots. Repeat on the normal side, then with long points.
* Move the camera with darts still embedded. Check for duplicate scores and premature clears. Play with two people and check the delay from pulling the darts to seeing the next player.
* Keep the original JPEGs, auto7 PNGs and a separate dartnet_log.txt for each mode. Record the time and true score of a completely missed throw. Include unexpected scores, slow callbacks and any extra-dart warning after a pull.

## How Auto 7 scores

A faint Personal mark can aim a shaft search without becoming a score. The search requires an aligned before-image, an isolated contact, the expected shaft direction for that camera side, agreement on the score and visible change along the shaft. If the motion search gives an ambiguous contact, Auto 7 can recenter the crop on a pixel instead of snapping to an eight-pixel grid. It checks the shifted estimate in both orientations. These views count as one observation. The camera must supply a fresh frame to confirm a new shaft-only contact.

In development, repeating an image containing a blurred moving dart produced a false S1. The extra search now requires at least 24 changed grid locations after allowing two pixels of registration error. The original Auto 6 path remains available with its own gates. A distant weak mark can no longer prevent a strong isolated wire call from receiving shaft review. That correction requires two frames with reflected agreement. No model was retrained.

The camera loop caches the brightness and horizontal and vertical derivatives of the fixed reference at each pyramid level on first use. A new anchor creates a new cache. In a desktop JDK 17 comparison, all 242 outputs matched the uncached tracker exactly, including corners, shift, residual and aligned grayscale view. Median mean time across seven alternating passes was 3.403 ms per frame uncached and 2.276 ms cached, including anchor creation. This benchmark covers tracking only. Actual phone latency is still unknown.

## Evaluation limits

The paired replay uses previously reviewed development images and known prior dart positions. It repeats a static after-image up to three times. The simulated masks replace a disk at the labelled contact with pixels from the prior image. The dropout test removes every new Personal mark, including weak hints. The 14-pixel test uses a larger mask on the same throws. It measures sensitivity to stronger occlusion. The idle test shifts a still board two pixels in each axis and adds eight brightness levels. None of these measure live phone accuracy or complete camera recovery. Keep incoming sessions separate from training.

## Results

| Correct outcomes | Auto 6 | Auto 7 |
|---|---:|---:|
| Original throws | 163/165 | 163/165 |
| Masked, 10 px | 155/165 | 158/165 |
| Reflected subset, 10 px | 42/43 | 43/43 |
| Simulated deeper insertion | 155/165 | 155/165 |
| Masked, 14 px | 137/165 | 139/165 |
| Reflected subset, 14 px | 36/43 | 37/43 |
| No new dart on steady or removal pair | 215/217 | 215/217 |
| Shifted idle board | 382/382 | 382/382 |
| Original with all new Personal marks withheld | 103/165 | 113/165 |
| Masked, 10 px with marks withheld | 100/165 | 113/165 |
| Reflected subset, 10 px with marks withheld | 25/43 | 29/43 |
| Deeper with marks withheld | 92/165 | 102/165 |

The normal 712 cases include 165 throws in three conditions plus 217 negative pairs. Reflected examples are subsets. The 14-pixel test is additional. Auto 7 retained all previously correct scores. Correct scores went from 473 to 476 of 495 positives. Unscored throws fell from seven to five and wrong or multiple scores from 15 to 14. The 10-pixel mask now scored the missed S6 and D8 and corrected an opposite-side S14 to D14. The larger mask recovered S6 and corrected S14 to D14. One throw outside the double ring still went undetected in all three normal variants. Two simulated deeper throws, S8 and D8, also remained undetected.

With every new Personal mark withheld, correct scores increased from 295 to 328 of 495. Unscored throws fell from 195 to 162, with five incorrect scores in each version. Neither mode scored any of the 217 negative pairs in this run. Full-board ShaftNet passes fell from 330 to 278 and local passes rose from 834 to 1,168.

Auto 6 requested 22 full-board and 553 local ShaftNet passes in normal replay. Auto 7 requested 19 and 576. First-frame scores went from 363 to 362 because the corrected D14 needed a second look. Inference counts omit Personal, camera conversion, display and file writes. Check end-to-end delay, including the 90th percentile, on the phone.

## Reproduction

Use the local assets and private cache from [Auto 5](auto5_phone_test.md) and JDK 17. The optional camera benchmark consumes the existing local fixed-anchor motion sequences. The file format is described in FlowCheck.java. Use fresh output names for new experiments.

```powershell
$p=".\.venv-export\Scripts\python.exe"
$s="models/shaft_dev"
.\gradlew.bat :core:jvmTest :app:testDebugUnitTest :app:assembleDebug --offline --console=plain '-Dreplay.mode=none'
$std=(Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib" -Recurse -Filter 'kotlin-stdlib-2.2.21.jar' | Select-Object -First 1 -ExpandProperty FullName)
$cp="$std;app/build/tmp/kotlin-classes/debug;core/build/libs/core-jvm.jar"
$java="$env:JAVA_HOME\bin\java.exe"
& $java -cp $cp training/FlowCheck.java "$s/moves.bin"
& $p -B training/eval_auto5.py "$s/auto5cache" --java $java --classpath $cp --auto7 --out "$s/pair7b.jsonl"
& $p -B training/eval_auto5.py "$s/auto5cache" --java $java --classpath $cp --auto7 --dropout --out "$s/drop7b.jsonl"
& $p -B training/eval_auto5.py "$s/auto5cache" --java $java --classpath $cp --auto7 --idle-shift --out "$s/idle7b.jsonl"
# Only create the extra cache if it does not exist.
if (!(Test-Path "$s/mask14")) { & $p -B training/prepare_auto5.py "$s/data" "$s/mask14" --mask-only 14 }
& $p -B training/eval_auto5.py "$s/mask14" --java $java --classpath $cp --auto7 --out "$s/stress7b.jsonl"
```

For phone analysis run `training/audit_auto_visits.py FOLDER` on a folder with a single trimmed session log and original captures. Run `training/replay_auto3.py FOLDER --shaft` for selected diagnostic PNGs. Identify the mode by the `auto7=true` header. Look for `auto7 hint` and `auto7 phase`. Shared paths retain older diagnostic prefixes.
