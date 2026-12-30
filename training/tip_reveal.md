# Auto 5 visible tips and video review

30 December 2026 · Android debug trial · Personal RGB v1

## What to try

Install the tip reveal debug APK over the camera settings build. Select **Settings > Camera scoring > Use recommended settings**. Check Auto 5, GPU on and higher precision, accuracy-first, close-pair zoom and far-miss off. Keep Miss review in confirmation mode. See [camera settings](camera_settings.md) for rollback.

1. Play two-player X01. Start with a clear board. Throw a close pair with the back point hidden. Leave the score alone. Expose the point without moving its contact. Check that the rear dart scores once for the current player and the front score stays put.
2. Repeat by removing just the front dart. Pause with one still visible. Check the visit stays open. Then clear the board and check a single handover. Aim the next throw at the same target promptly.
3. Repeat with **Behind** entered manually for dart two. The original score should stay. When **Review** appears, keep it, correct that slot or count a separate third throw. Check the player and total before pulling. A late review must never edit the next player.
4. Repeat on the other camera side. Include a near-wire pair, a hand passing with no throw, a crowded treble, a shifted camera and a partial pull. Record the actual first visible score, any duplicate, the player, and the time to the first correct display. Keep uncertain contacts unlabelled.

## What changed

* Verified Auto 5 keeps the scored position when a single ambiguous mark shifts. It suppresses tentative scores during detected hand motion and recognizes raw and corrected readings of the same contact. A normal visible impact still has its existing fast path.
* With little image change, a distinct pair 6–12 mm apart can score on the third fresh stable detection. Both marks need at least 0.75 confidence. The known contact must match within 2 mm. The new contact must stay in the same segment within 1.5 mm and clear the wire by at least 2 mm and the estimated calibration uncertainty. Counted observations are 100–1,100 ms apart. The existing slower rules still apply outside these conditions. A provisional match also guards against counting a nearby shaft mark.
* A single nearby **Behind** slot within 16 mm can acquire a camera position once. Its manual score is preserved. The review is optional and expires when the visit changes or the camera pauses. Multiple plausible hidden slots, a fully obscured point or a merged detection may still need manual correction.
* The five-second stale-dart guard usually rejects a repeat within 4 mm of the last visit. Auto 5 can now allow the first throw after verified empty images if two consecutive fresh readings independently show local change at that spot. An interruption, a relocated clear or a missing original empty reference disallows this exception.

## Checks and limitations

The desktop replay compares original Auto 5 to verified Auto 5 using cached Personal outputs, the Kotlin tracker and video arrival code. It repeats each final image up to three times. The numbers below count correct outcomes for both trackers. Negative rows require silence.

| Development replay | Original images | Masked | Deeper | Negative |
|---|---:|---:|---:|---:|
| Before and after, 712 cases | 162/165 | 145/165 | 155/165 | 215/217 |
| Late detections on frozen pixels, 479 cases | 99/103 | 69/103 | 92/103 | 170/170 |

Ten ordinary cases took one extra look. Both configurations produced false scores on two ordinary negative cases. The late simulation reuses cases with old darts and holds the final image constant while the detections change. Two masked errors during development led to the provisional neighbour and wire guards. Both now wait through the three-look window. The final paired scores show no measured improvement on this cache. Synthetic tracker and game tests cover the specific reveal, edit and handover paths. Fresh independently observed games are still needed to check real speed and accuracy. See the [Premium release plan](premium_release_plan.md).

Run the existing `training/eval_auto5.py` command with `--verified`, then with `--verified --late-tip` and a separate output. Use the debug app Kotlin classes, core JVM jar and Kotlin standard library from the same build. No new weights or release defaults are involved.

## Private frame review

For a short diagnostic run, enable **Save impact sequences** and camera photos if desired. Disable capture again after the test. Keep each session's original log, photos and sequence ZIPs together locally. Use a new output directory for each review. Run from the repository root.

```powershell
$py = ".venv-export/Scripts/python.exe"
$session = "PATH_TO_ONE_SESSION"
$out = "models/reveal/new-session"
& $py -B training/sequence_v4.py --root $session --out $out
& $py -B training/audit_auto_visits.py $session --timeline "$out/decisions.jsonl"
& $py -B training/review_sequences.py --index "$out/sequences.jsonl" --timeline "$out/decisions.jsonl" --out "$out/clips"
```

Open `clips/index.html` locally. Use the arrow keys to step and mark the first visible frame. Overlapping windows share marks. Export the marks before closing. Load an export into an unmarked review to resume. Keep the HTML, frames, decisions and annotations private. The viewer omits source paths and makes no network requests.

Camera hints start hidden. Mark observations before looking at them. A trigger can occur before or after an impact. Game decisions appear only when session, video frame ID and timestamp all match. One frame can have several decisions. A scored dart consumes a slot, a reveal binds an existing one and a rejected callback adds nothing. Pull callbacks, deferred handovers and reveal edits remain separate timeline entries. First detection to acceptance excludes the wait for first detection and display rendering. Older logs have unknown game acceptance. Clips can omit entire throws and cannot establish the missed-throw rate.
