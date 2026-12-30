# Personal RGB field test and recovery

## What failed on 29 December 2026

Both sessions used Auto 5 with GPU, auto side on and zoom and far expansion off. On the RGB phone the parity probe passed twice. A clear callback at 21:53:09 was followed by S19 at 21:53:11 and D10 at 21:53:13. When the camera changed sides, all four raw calibration points moved substantially. The empty board in the new view had a different visible rim and padding. Recorded blank checks at 21:53:26 had peak residuals of 90 and 83 against the old empty view. The blocking threshold was 22.

The tracker kept both contacts. At 21:53:55 the JPEG shows a single S12, while the camera reported S19, D10 and S12. The detector continued reporting new positions, including 217 fresh looks with three known darts and a new mark before the restart at 21:56:37. The three-dart limit suppressed further scores. A callback records delivery to the game and does not guarantee that the game accepted that score.

| Measurement | Verified pull | Personal RGB |
|---|---:|---:|
| Saved JPEGs | 115 | 110 |
| Logged score callbacks | 67 | 53 |
| First detection to callback, median / p90 | 482 / 921 ms | 462 / 874 ms |
| Recorded corrections | 6 | 2 |
| Empty captures with any labelled darts | 0 / 24 | 0 / 18 |
| Different tip sets vs desktop RGB reference | 15 / 40 | 0 / 55 |
| Different tip sets vs red and blue reversed | 1 / 40 | 24 / 55 |

The CPU comparison uses the original phone input PNG and recorded output, threshold 0.35 and five-pixel tolerance. Both CPU exports agreed. All 27 reflected RGB probes passed too. Session lengths, darts and throw distributions differ. Times exclude detection delays before first sighting and all missed throws. Zero disagreements on the probes cannot establish live accuracy.

On 224 reviewed and settled JPEGs from the two sessions, rectifying with reviewed corners and matching within 25 mm gave 253 correct scores out of 278 contacts for RGB versus 237 for reversed channels. An aggregate before screening on 2,657 rectified training JPEGs gave 90.2% correct scores per labelled contact, 93.0% recall and 105 extra marks. Close pairs gave 52 perfect pictures out of 66. Both measurements reuse consecutive pictures and imperfect labels. Neither is an independent benchmark.

## What changed

The regular pull rule still uses two calm independent looks. If that check fails and all four corners moved over 18% of the previous board diameter, the alternate check compares the face and the area around the doubles separately. It requires a usable registered view, low padding, all counted contacts in the scoring area, a visible difference near each old contact in both comparisons and three fresh blank looks within 2.5 seconds. An interruption invalidates the run. Normal scoring and model assets are unchanged.

Repeated disagreements can reveal **Board empty?**. It asks for confirmation. With scores on the turn this ends the visit, counting unrecorded darts as misses. With zero hits it resets camera tracking for the same player. Check the scores and physically remove every dart first. The same choice is in the game menu. A revision check protects the next visit and a camera generation number invalidates queued callbacks on a confirmed reset.

For the incident, run `training/replay_relocation.py` with the original empty, occupied and final JPEGs, at 21:53:09.725, 21:53:13.677 and 21:56:29.193. Set `--classpath` to the built core JVM jar and Kotlin stdlib. The visual check accepted 12/15 empty views and blocked all 14 occupied views in that interval, excluding one unsettled correction. The photos are seconds apart and cannot reproduce the live three-look timing. A tracker test exercises interruption, reacquisition and scoring for the next visit.

The earlier isolated visual replay still approved 221 clear views, rejected 21/22 occupied views and all eight obscured views. One barely visible untracked dart near the cropped rim still passed. That replay lacks original counted positions. The older suite still approved 73/74 clear views. The phone test should cover both sides, a partial pull, a full pull during movement, returning to the same target, and a real two-player handover.

## Personal fine-tune

On 30 December 2026 the owner uploaded `personal_after_ab.zip` as the private dataset `yaswann/darts-mine-after-ab` v1. The archive includes the best five-class Personal checkpoint from epoch 25, validation AP 0.83904. It also includes 5,484 image-label pairs from 2,610 new photos with 3,396 labelled contacts. The four extra close views for each of 66 sources follow the original recipe.

Of 2,744 new photos, exclude 35 duplicate images, 29 unsettled frames, 21 cropped calibrations and two flagged four-mark labels. Defer a further 47 for possible missing contacts, ambiguous pull frames or uncertain positions. Preserve difficult examples where the manual labels were supported. Model disagreements alone are insufficient to change contact coordinates. Originals, logs, raw probes, unrelated public data and the 136 unlabelled impact clips stay local.

The notebook checks input manifests and the checkpoint hash, combines 42,696 original and 5,484 new training views, reuses 739 validation views and keeps 238 test views outside the training workspace. Its default is ten additional epochs of YOLOX Tiny 640 at batch 16 with a fresh optimizer, reduced learning rate, one warmup epoch and validation every epoch. It copies the best checkpoint before exporting both original and RGB-folded graphs. Compare the candidate with the current app on fresh sessions before changing any APK assets. The two historic holdouts have been inspected before.

### Personal v2 run

[Private Kaggle notebook](https://www.kaggle.com/code/yaswann/open-darts-yolox-personal-v2) version 1 (kernel 156262748) was submitted on 30 December at 08:06 UTC. Both dataset versions were verified as v1 at submission. The only other input was `yaswann/darts-mine-all`. The notebook requests a single T4 and uses Internet for packages and YOLOX at `6ddff48`. The peak learning rate is 0.0005 at batch 16. The last two epochs disable affine augmentation. Epoch numbers restart at 1.

Check session status before submitting another version. Look for the verified epoch and AP, 48,180 train and 739 validation images after conversion, and the final best AP. Keep the root `best_ckpt.pth`, `dartnet.tflite` and `personal_rgb.tflite` together in a fresh private directory. The working directory also holds `YOLOX_outputs/dartnet/` with the training log and rolling checkpoints. If export fails, check that directory and the root for the validation best. The latest weights may differ from the best. Verify the exported pair locally before any app change.

### Recovery from the cancelled run

The original Personal v2 run ended with `CANCEL_ACKNOWLEDGED`. The two completed validations scored 73.32% and 75.38% AP across the five classes. Dart AP was 53.37% and 56.32%. The original v1 best scored 83.90% overall. The recovered checkpoint is for further training. Keep v1 on the phone.

The trainer log and TensorBoard both end at 09:27:20 UTC on 30 December, epoch 3, iteration 2850 of 3012. The last visible 47/47 was a validation progress bar. No third validation or epoch 3 weights were saved. All three archived checkpoints have identical model tensors. The epoch 2 best and last_epoch files are identical, while latest has the older best AP metadata from before validation. The log gap alone cannot identify the cause of the interruption.

The [private retry](https://www.kaggle.com/code/yaswann/open-darts-yolox-personal-v2-retry) is kernel 156314900, **version 2**. Version 1 was missing its weight input because Kaggle rejected the cancelled kernel as a source. Version 2 uses the same two image datasets plus private `yaswann/darts-personal-v2-epoch2` v1, containing only `best_ckpt.pth`. The downloaded copy matched SHA-256 `b33521faf91918d3f453400abcc852c56b36375e1f7d0d251ee57607e850d432`. The generated notebook requires that file and checks the epoch, five-class head and exact image and annotation counts. It starts a fresh ten-epoch schedule with the same settings. It cannot silently fall back to epoch 25.

Generate the retry with `python -B training/personal_update_notebook.py --recovered --out models/personal-retry.ipynb`. The default still generates the original v1 starting configuration. Both now redirect each child process to a temporary file and forward new output to the notebook. A message after a minute of silence only indicates that the child is still open. To check progress, use the iteration numbers, validation metrics and checkpoint writes. With an authenticated Kaggle CLI, use `kaggle kernels logs -f yaswann/open-darts-yolox-personal-v2-retry/2`. For Kaggle MCP queries use version label `v2`.

### Retry results, 30 December

The private retry finished all ten epochs. Epoch 10 was best at 82.7172% validation AP across the five classes, with 60.367% dart AP. The corresponding Personal v1 figures were 83.9044% and 59.782%. The root and trainer copies of the best checkpoint were identical. The model loaded strictly and all tensors were finite. The checkpoint and original TFLite agreed at the 0.35 dart threshold on 24 sampled flat inputs. On 385 archived phone inputs including 91 reflected views, the two v2 CPU graphs had no threshold flips or decoded tip disagreements. Maximum score difference was 0.0000185 and maximum coordinate difference was 0.000245 pixels.

The following comparisons use the same reviewed corners, automatic reflection rule and single RGB pass for both models. Matches use a 25 mm radius. Scoring requires the correct segment and ring. Extra marks are per image. The test archive has two views per original, so the 238 views represent 119 photos.

| Set | Personal | Correct / contacts | Missed | Matched wrong | Extra | Perfect photos | Tip error median / P90 mm |
|---|---|---:|---:|---:|---:|---:|---:|
| Holdout validation | v1 | 553 / 569 | 10 | 6 | 6 | 350 / 370 | 0.84 / 2.07 |
| Holdout validation | v2 | 555 / 569 | 8 | 6 | 6 | 352 / 370 | 0.83 / 2.14 |
| Holdout2 test | v1 | 142 / 151 | 5 | 4 | 4 | 112 / 119 | 1.00 / 1.92 |
| Holdout2 test | v2 | 142 / 151 | 4 | 5 | 3 | 113 / 119 | 0.98 / 1.97 |

On Holdout2, v2 gained one correct contact and lost one. Both changes were among the 115 reflected photos. The four direct photos cannot establish performance from that side. The validation gains came from two direct photos. Keep v1 for the [handover trial](auto_clear_trial.md). These historical sets include repeated appearances. The new phone log has no images for a head-to-head replay. A comparison on fresh games, including GPU output and both camera sides, is still needed before promoting v2.

To reproduce, use the existing V4 photo index and run `training/check_personal_colors.py` for each RGB graph with `--source Holdout` and `--source Holdout2`. Use the RGB rows. For parity run `training/audit_inference.py Screenshots/Training-auto-5-plus --original <v2-original> --candidate <v2-folded> --out <new.jsonl>`. The saved phone outputs came from earlier models. Only the candidate versus original CPU comparison tests the v2 fold.

### Reproduction

Run from the repository root in the export environment. Use a fresh output directory and retain the local review decisions from the same index.

```powershell
$work = "models/new-private-build"
$weights = "models/personal_v1_155565962/best_ckpt.pth"
$rgb = "app/src/debug/assets/personal_rgb.tflite"
python -B training/prepare_v4.py --out "$work/v4"
python -B training/audit_v4.py --out "$work/v4"
python -B training/pack_personal_update.py --index "$work/v4" --checkpoint $weights --out "$work/screening.zip"
python -B training/screen_personal_update.py --archive "$work/screening.zip" --index "$work/v4" --model $rgb --out "$work/screen.jsonl" --queue "$work/candidates.json"
# Use the visually reviewed deferral list, including any additional manual findings.
python -B training/pack_personal_update.py --index "$work/v4" --checkpoint $weights --defer "models/rgb_followup/deferred.json" --out "$work/personal_after_ab.zip"
python -B training/personal_update_notebook.py --out "$work/kaggle_personal_update.ipynb"
```

If photos or labels change, rebuild the index and review the deferral list before packing. Avoid evaluating a later model on these training sessions as though they were unseen.
