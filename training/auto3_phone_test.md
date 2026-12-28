# Auto 3 phone test

Auto 2 remains the baseline. Its saved preference key is AUTO. Auto 3 uses AUTO3 and takes effect when the next camera game starts. Both use the same Personal weights, BoardNet and automatic camera-side selection. See [the four Auto 2 games](auto2_phone_results.md).

## What changes during scoring

* A stationary board can reuse a measured calibration for five looks (Auto 2 allows two). Edge checks still run against the measured pose on each reuse. A failed check calls BoardNet immediately. Camera tracking and the hold during uncertain calibration remain in place. Fast swings and motion blur still need a live test.
* Standard Auto 3 remembers an isolated on-board impact with a local image change. Three fresh readings within 2 mm of the first over up to 3 seconds can recover it across gaps. Readings must be at least 100 ms apart with confidence at least 0.35 and a best of at least 0.50. Motion, occlusion and loss of alignment clear the history. The first sighting sets callback timing and order when two darts confirm together.
* A mark within 0.8 mm of a wire gets another fresh reading. An unstable weak neighbour or the weaker of two simultaneous close marks needs additional evidence. Partial disappearance on a full board without a hand gets more time before removal. These checks can add latency on difficult throws.

## Test on the phone

1. Select **Settings > Detection passes > Auto 3**. Use GPU with Close-pair zoom, Far-miss pass and Accuracy-first tracker off. Start a new camera game and check the Auto 3 label. Select Auto 2 in the same place for a control game.
2. Enable **Save camera photos** for diagnostics. Play the white patterned short points from each side first. Then try the long points. Include a few close pairs and move the camera between throws with scored darts still on the board. Note the time and true score of a completely missed throw. Correct wrong scores as usual.
3. Keep the original JPEGs and PNGs from Pictures/OpenDarts/Training and dartnet_log.txt together. Use a fresh folder on the desktop and record game boundaries. Keep this evaluation separate from training. For a speed comparison use the same settings on both modes, then optionally repeat with photo collection disabled.

## What the probes contain

Only debug Auto 3 with photo collection on saves selected fresh, aligned inputs. The collector accepts at most one outstanding probe and 40 per camera session. Repeated samples near the same point are limited to one every 750 ms. A PNG contains the full 640 RGB input, Auto3 metadata with the warp, orientation, marks, selected candidate and decision, and the raw little-endian float output in odAT for single-run looks. When a recent stable reference exists, the previous grey crop and contact estimate can be replayed. A skipped probe or a throw with no candidate can have no PNG. The ordinary JPEGs and log remain important.

The auxiliary model evaluates a 160-pixel before/after crop on the collector thread. Its estimates are observational. Do not treat a prediction, a correction-area centre or the absence of an edit as a verified tip. Raw output differences can include backend effects. Compare corresponding tip locations and scores as well.

From the project root using the export environment, run

```powershell
python training/export_shaft_crop.py models/shaft_dev/v3/epoch-5.pt app/src/debug/assets/shaft_auto3.tflite
python training/replay_auto3.py Screenshots/SESSION --shaft
```

Omit --shaft to compare only the Personal model. The replay prints one JSON record per PNG. Tip arrays contain x and y in model pixels and confidence, with mirroring preserved. Shaft coordinates are board millimetres. Compare corrected scores, misses, doubles counted twice, genuine close pairs, motion recovery and median/P90 first-seen-to-callback time. Record any delay before the first detection separately.
