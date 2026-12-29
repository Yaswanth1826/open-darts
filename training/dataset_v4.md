# Dataset V4 and impact collection

## Phone trial

Finish the Auto 5, 6 and 7 comparison using their original APKs. Keep each session separate and copy the original images and log before switching builds. The collection build updates the same debug app and uses its existing detectors. Auto 2 remains the rollback.

1. Install `models/personal_v1_155565962/open-darts-collection-v4-debug.apk` on Android 10 or later. Under **Settings > Help improve camera scoring**, enable **Save impact sequences**. Also enable **Save camera photos** for matching full-resolution color images and corrections. Each switch works independently.
2. Select your preferred Auto 5, 6 or 7 mode and start a fresh camera game. Use GPU with the extra passes off. Check that **Clips** appears in the status and increases after a short visit. End the camera game normally so the last burst can finish. Check for ZIPs in **Download/OpenDarts/Sequences** before a longer session.
3. Start with white patterned flights (short points) on the opposite side. Include a close pair, a camera move with darts embedded, and a normal pull. Then cover the other side and longer points. Keep each setup in a separate camera session. Correct misses in the app where possible. Record the true score and approximate time for missed throws or false scores. A score alone cannot identify the exact impact point.
4. Copy the original ZIPs, the contents of **Pictures/OpenDarts/Training** and the game log together under `Screenshots/Training-sequences-<date>-<setup>/`. Preserve filenames and keep sessions distinct. Disable the switch after collection. Delete the ZIPs in Files separately from Gallery photos.

The opt-in recorder includes the entire upright camera view, including anyone in it. There is no audio or upload. Each ZIP holds a sequence of lossless grayscale frames plus metadata. These are training samples at the video loop cadence, typically 480 by 360 at up to about 15 Hz during normal tracking. Frame times are analyzer wall-clock milliseconds. Timing varies under load, and individual frames can be skipped.

The recorder keeps up to 650 ms before motion and normally 950 ms after. Nearby activity can extend this to 1.8 s after the trigger, with at most 36 frames total. A pause over 500 ms or a size change breaks the window. Closing the camera flushes a partial window with at least two frames. Board motion, raw luminance changes, tracking interruption, pending candidates, scores and removals can trigger recording. This includes some unscored events, hands and camera shakes. Quiet misses can still escape recording. A late inference result may arrive after a clip closes.

Compression and MediaStore writes run in the background. The writer holds one active and one waiting ZIP. A minus count shows dropped clips. Collection stops on storage errors, less than about 1 GiB free, unsupported frame sizes over 307,200 grayscale pixels, or a session budget of 96 bursts or 512 MiB of raw pixels. Reopening the camera starts a new session. Disk usage can accumulate across sessions. Check the phone for recording overhead before making latency comparisons.

## Build the local index

From the repository root in PowerShell, with private data under ignored directories, run

```powershell
$p = ".\.venv-export\Scripts\python.exe"
& $p -B training/prepare_v4.py
& $p -B training/audit_v4.py
& $p -B training/sequence_v4.py --previews
& $p -B -m unittest discover -s training -p 'test_*v4.py'
```

The index is under `models/dataset_v4/`. Rebuild after new captures or reviews. The photo scan includes the legacy training and holdout folders plus Training281226-1 through -3, Training-autoN and Training-sequences folders recursively. Keep Auto 5 to 7 data under `Screenshots/Training-auto5` and equivalent folders. It skips unrelated directories including To_Delete. Public images are counted separately and excluded from personal training.

* `photos.jsonl` records source, status, decoded pixel digest and available links. `train.jsonl` contains only eligible historical reviewed source labels. The historical holdouts have been inspected and cannot serve as blind end-to-end tests. New captures stay reserved even after review. Allocate whole sessions before adding any of them to training. Keep adjacent and overlapping windows, JPEGs and related sessions from the same game together.
* `review.json` is the initial queue. `priority.json` puts player corrections first, then prioritizes the opposite angle using camera geometry. Use `& $p -B training/label_photos.py --queue models/dataset_v4/priority.json` for manual review. Check all four wires and mark each real contact before advancing. Skip uncertain contacts with X. A blue diamond is the center of the specified score region. The V4 queue starts new photos with no prefilled dart contacts. Quitting leaves the current photo unsaved. For suspicious historical labels, use `--queue models/dataset_v4/recheck.json --again`.
* `sequences.jsonl` records session, trigger, time coverage and exact photo links. `sequences_summary.json` reports invalid ZIPs. Previews show every frame in order and milliseconds relative to the trigger. Preview images are private. Absence of a score hint does not establish a miss. Review arrivals, removals, hands and camera moves separately before training. Reserve whole fresh games for blind testing before comparing models.

The temporal reader validates the ZIP without extracting paths. Each `<frame id>.y` is an upright row-major uint8 plane. The `open-darts-sequence-1` manifest records a random camera-session UUID, frame IDs, times, trigger, interruption and any available flow, inference or score hints. Flow and board points use original camera coordinates. For the center of a two-by-two averaged pixel, map a full-resolution coordinate with `(x - 0.5) / 2` on each axis. Saved automatic and correction JPEG metadata can link by `sequenceSession` and `sequenceFrame`. The latter identifies the photographed frame, which can be later than impact.

## Initial snapshot on 29 December 2026

Of 21,773 original JPEGs, 19,588 reviewed training sources passed filtering, including 886 with contacts under 10 mm apart. The legacy holdouts contain 370 and 119 usable photos. Nine historical photos had out-of-frame contacts and were excluded. Nineteen retained photos with more than three marks also merit review. Of 1,278 newer images, 12 were duplicates and 15 unsettled. The queue holds 1,251 photos including 32 correction images.

Using the projected horizontal board radius ratio above 1.04 as in the Auto replay, the left radius is longer in 229 reviewed train images and an estimated 577 pending images. Only 171 training images and zero pending images exceeded 1.20. The new data could improve moderate opposite angles. Strong oblique views still need coverage. This is a geometry estimate from corners. It cannot certify point length or visibility.

Public inventory found 16,050 DeepDarts images and the labels file, plus 7,354 train, 708 validation and 388 test image-label pairs for DartScribe. Label compatibility and overlap need checking before any combined experiment. No phone sequences or Auto 5 to 7 results were present at snapshot time. No model was trained.

## Verification

Debug APK SHA-256 `1f1bf8cbc6c847f641f009199ec3e221ba2f41e4a9cbe06b522407af721c80f8`. APK v2 signing matches Auto 7. All five packaged models and Auto 2 to 7 archives verified. The offline Gradle run passed 362 core and 226 app JVM tests. Six Python tests passed. A synthetic ZIP from the Android unit test imported successfully with the expected partial context. Run `training/sequence_v4.py --root app/build/sequence-test --out models/shaft_dev/sequence_interop --previews` after the test to reproduce. In a separate local motion check, 22 eleven-frame motion samples triggered 22 windows and retained all 242 ticks without a detector. This checks recorder behavior only. Device writes, usable impact coverage, thermal load and scoring latency remain unmeasured.
