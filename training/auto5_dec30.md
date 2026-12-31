# Auto 5 field review and Build 3

For the newer APK and follow-up checks, see [Auto 5 Build 4](auto5_build4.md).

31 December 2026 · Android debug · Personal RGB v2

Install **Open-Darts-Build-3-Personal-v2.apk** over the previous debug app. Check **Settings → Camera scoring → Next camera game** for **Build 3** and **Auto 5 (Personal RGB v2)**. The settings footer should show **0.1.0-debug.3**. The first Personal v2 APK and the earlier v1 trials shared a version number. Only the older v1 trials contained the **Board empty?** button. The [v2 model and settings](personal_v2_trial.md) are unchanged from Build 2.

## What happened on 30 December

The Training301226 log covers 21:06:45 to 21:30:13. Every camera startup used Auto 5 with `personal_rgb.tflite` (v1). The app accepted 129 scores. The median time from first mark to acceptance was 411 ms and the 90th percentile was 707 ms. There were 42 automatic pulls and one manual clear. All recorded pull callbacks were for player 0 returning to player 0. No dart remained visible in the 42 saved automatic pull photos. These observations cannot establish the number of unrecorded throws or validate two-player turn order.

The 208 JPEGs include two edits. S5 to S12 involved overlapping tips. S4 to T4 was about 0.02 mm outside the app's treble threshold at the recorded coordinates. That distance describes the calculation only. The image cannot locate a physical tip that precisely. Keep the scoring boundaries unchanged. Prioritize multi-frame review of close groups and wire calls.

On the 70 original PNG inputs, the CPU v1 detections matched the phone on all 70 and v2 matched on 69 at confidence 0.35 with a five-pixel tolerance. Both models found zero tips in all 42 rectified pull JPEGs. Both matched the recorded tracker count in 124 of 129 arrival JPEGs. These comparisons measure agreement. The phone's detections are not independent labels.

## The stalled visit

Two singles in 20 were followed by a miss roughly 204 mm from the centre. The camera shifted between throws. At 21:10:32 all three darts were visible. When the original framing returned, the tip of the miss was outside the picture. The earlier visual check rejected all three later clear samples. Both models detected all three tips in the occupied image and none in the clear images.

Build 3 can retire this specific completed visit after three fresh, calm checks within 2.5 seconds. The miss must be at least 190 mm out, visible in the occupied image, and in padding in both the current and original empty views. The camera must return close to its initial pose. Both separate on-board contacts must show removal evidence and the playing surface must match the empty view. A timeout cannot end a visit.

The tracker keeps a separate record of the unseen miss across camera recreation. It consumes no slot for the next player. A returning mark at that location cannot score again until two fresh clear views show a change at the original tip. A genuinely new miss at the same hidden location can therefore be suppressed until the spot is seen clear.

The visual check blocked four occupied views and accepted three clear ones in isolation. Two clear views precede the manual tap and one follows it. The saved views were about seven seconds apart. Continuous timing and interruption handling were exercised separately with simulated frames. The older 28 December camera-shift replay still blocked three occupied views and accepted both clear ones.

The 1,228 older snapshot comparisons gave identical results before and after the change. The image check alone still accepted two occupied images. Desktop v2 detected a tip in both at confidence 0.88 and 0.84, which would block a clear on those frames. Keep the independent detector check and the multi-frame requirement.

## Reducing unnecessary searches

The phone ran 671 auxiliary shaft searches, median 105 ms, with three eligible proposals and zero confirmed recoveries. A two-pixel shift can move enough bright wire pixels to trigger a full search. Build 3 requires four sampled points that still show new structure after allowing for that shift. This filter applies only to initial Auto 5 full-board searches. The main Personal detector, local wire reviews and confirmation retries keep their existing paths.

| Replay with verified Auto 5 and v2 | Cases | Full searches before → after | Changed score or timing decisions |
| --- | ---: | ---: | ---: |
| Ordinary | 712 | 53 → 20 | 0 |
| Delayed tips | 479 | 0 → 0 | 0 |
| Simulated loss of new Personal detections | 712 | 494 → 458 | 0 |
| Static board with camera shift | 382 | 0 → 0 | 0 |

These sets overlap. Every skipped search was on a negative pair. The ordinary replay still has one false 25 on a crowded bull. The reduction in network calls does not predict phone latency or power savings.

## Reproduce the checks

Use `training/audit_auto_visits.py` on Training301226. Run `training/replay_auto3.py` once per model with `--personal` and `--jsonl`, then use `training/compare_probes.py` for the local viewer. For the scoring table use `training/eval_auto5.py` with the same v2 cache and `--verified` before and after the change. Repeat with `--late-tip`, `--dropout` and `--idle-shift` separately. Compare the `auto5_verified` outputs in corresponding rows, including the confirmation look.

For the visual check, set `$cp` to the built core JVM jar and Kotlin standard library classpath. Use the training environment with Python, OpenCV and Java 17 available. Explicit samples are diagnostic and carry no inferred labels.

```powershell
$folder = 'Screenshots/Training301226/Training'
$times = '211018-311','211021-117','211027-547','211032-337','211038-807','211045-805','211052-394'
$samples = $times | ForEach-Object { "$folder/20261230-$_.jpg" }
python training/replay_relocation.py "$folder/20261230-211002-130.jpg" "$folder/20261230-211032-337.jpg" `
    --samples $samples --classpath $cp --out "$env:TEMP/open-darts-301226.json"
```

## Next phone check

Play a two-player leg with the whole doubles ring visible. Leave one scoring dart in place after removing the others and verify the current player stays active. Then remove it and check for exactly one change of player. Repeat with a high miss, a small camera shift and the next player throwing at the same segment. Check a rotation during retrieval and a correction through **BACK**. Save the log with the build line and short clips if available. Compare accepted scores with a separate throw record.
