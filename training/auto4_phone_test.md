# Auto 4 video detection

## Phone trial

Finish any Auto 3 game and copy its logs and original photos first. Auto 4 uses the same package and signing certificate. Installing it updates the same app. The older modes remain selectable and an existing Auto 3 choice stays on Auto 3.

Choose **Settings > Detection passes > Auto 4**, GPU on, Accuracy-first tracker, Close-pair zoom and Far-miss pass off. Start a new camera game and verify the Auto 4 indicator. Accuracy-first disables independent recovery. Photo collection is optional for scoring. Turn on **Save camera photos** for local diagnostics.

* Try the white patterned short points on both camera sides. Then repeat with long points. Record real misses, wrong scores, duplicate marks and their times. Include close darts and a few normal pulls.
* With darts still on the board, move the phone gradually and then reposition it abruptly between throws. Watch for duplicates, missing marks and how soon the next throw scores.
* Preserve the original JPG and PNG files in Pictures/OpenDarts/Training and dartnet_log.txt. Keep Auto 3 and Auto 4 sessions in separate desktop folders. Record start/end times for each game. No video upload is required.
* Compare median and P90 callback time under the same settings. The clock starts at first detection. A video change can precede a detection or come from a hand. Log onset is a diagnostic hint. Capture impact-to-display timing separately before making end-to-end speed claims.

## Implementation

CameraX checks luminance at most once per 65 ms, including while scoring is busy. A short history of 96 by 96 aligned views watches for changes. A single worker owns model execution and GPU delegates. It accepts a fresh RGB frame only when free. It wakes for activity, motion, uncertain alignment and pending marks, with a 500 ms idle check. Actual rates depend on the phone.

A sparse multiscale Lucas-Kanade fit tracks pan, roll and uniform scale from a fixed BoardNet keyframe for up to 1.8 s. The previous transform seeds the search. Edge agreement in all quadrants and overall residual limit drift. Loss triggers independent BoardNet measurement and discards pending observations while keeping scored darts. Perspective changes and large jumps can exceed the lightweight fit. Auto 4 uses this Kotlin implementation, separate from the desktop OpenCV experiments.

For standard Auto 4 scoring, Personal still takes priority. A change without a new Personal mark can run a 640 by 640 before/after ShaftNet without requiring a proposed location. Old darts must be accounted for. The model uses the existing shaft v3 checkpoint in a separate full-board TFLite asset. It checks distributed votes and a visible change along the predicted shaft, including when nothing changed around the buried tip. Two fresh estimates against one reference must agree in score and within 2 mm. The tracker excludes motion, hands, stale evidence, unresolved candidates, crowded contacts within 20 mm, wires closer than 2 mm and full visits. A changed-pixel signature can keep a recovered dart present. Existing Personal scores are never shifted by this path. A wrong Personal mark can still win. The model assumes at most one new arrival per pair.

Logs include auto4 shaft, auto4 recovered, auto4 interrupted, video sequence and tracking time on scoring lines. Selected auto4-*.png probes have the same limits and format as Auto 3. Full-board shaft probes add an odBK chunk holding the canonical prior greyscale input. Probe eligibility differs from final score delivery. Auto 3 diagnostics retain their original format. No full video is stored.

## Offline results on 28 December 2026

A controlled motion test used 22 images sampled every eighth JPEG in Training281226-3. Each sequence used the starting recorded pose, five gradual steps of two degrees, 13 pixels right, four up and 1% zoom out, then five back to the original. The lightweight tracker followed 220/220 steps with maximum corner error 0.27 px. For an abrupt jump of all five steps at once it declined 22/22. CPU BoardNet and the Kotlin calibrator acquired 22/22 displaced images. The median largest corner difference was 1.18 px, P90 2.01 px, relative to the transformed starting fit. Tracking rejected 22/22 central occlusions. This does not measure phone blur, real perspective changes or absolute calibration accuracy.

The independent proposal test withheld every new Personal mark and supplied previous positions and registered images from reviewed data. The same after-image is repeated for the second look. It uses desktop CPU TFLite inference and the Android Kotlin decoder and proposal rules. The scores below are eligibility results before live tracker checks. The 10 px mask is synthetic. These sets were inspected during development and informed the change from local contact evidence to shaft evidence.

| Arrival pairs | Correct proposal | Wrong proposal | Skipped |
| --- | ---: | ---: | ---: |
| Validation original | 66 | 1 | 53 |
| Validation masked | 66 | 1 | 53 |
| Opposite original | 27 | 1 | 17 |
| Opposite masked | 24 | 0 | 21 |

There were no proposals on 148 steady and 69 removal pairs. Saved Personal predictions missed two original arrivals and eight masked arrivals. The final gate proposed the correct score for one and four respectively, with the remaining misses skipped. This includes one unresolved masked miss on the opposite side. The earlier square contact check recovered zero and one respectively. The samples are small. Independent eligibility does not measure the total live accuracy gain. Two real successive frames and an independent phone session are needed. No Android latency measurement yet.

## Reproduce

Use the local export Python environment and JDK 17. Personal, BoardNet, the Auto 3 shaft asset, reviewed archives and private checkpoints must be available locally. Generate the Auto 4 model before packaging.

```powershell
$work = "models/shaft_dev"
$py = ".\.venv-export\Scripts\python.exe"
& $py training/export_shaft_crop.py "$work/v3/epoch-5.pt" app/src/debug/assets/shaft_auto4.tflite --size 640
.\gradlew.bat :core:jvmTest :app:testDebugUnitTest :app:assembleDebug --offline --console=plain '-Dreplay.mode=none'
$std = Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\org.jetbrains.kotlin\kotlin-stdlib" -Recurse -Filter 'kotlin-stdlib-2.2.21.jar' | Select-Object -First 1 -ExpandProperty FullName
$cp = "$std;app/build/tmp/kotlin-classes/debug;core/build/libs/core-jvm.jar"
& $py training/eval_auto4.py "$work/data" --java "$env:JAVA_HOME\bin\java.exe" --classpath "$cp" --personal "$work/val_fused3.json" "$work/opposite3.json"
& $py training/eval_auto4_motion.py Screenshots/Training281226-3/Training --java "$env:JAVA_HOME\bin\java.exe" --classpath "$cp"
& $py training/replay_auto3.py Screenshots/SESSION --shaft
```
