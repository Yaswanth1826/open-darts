# Premium camera scoring plan

Android plan, 30 December 2026. These are engineering targets for a release decision. They have not been achieved or approved as product claims.

The first [visible-tip trial and private video review](tip_reveal.md) are ready for phone testing. Measure newly exposed tips separately from fully hidden contacts. Record duplicate scores, changes to the first dart, player switches and the delay from first visibility. Keep an independent record of missed throws.

## What the player should experience

Set up one phone, see whether the board is ready and play a whole two-player leg without visiting Settings. A throw counts once for the right player. A partial pull keeps the current visit. A clear board advances the match exactly once. If the camera loses the board, preserve scores, explain the problem and offer an immediate correction or keypad fallback. Start with X01 and verify the same camera events in Cricket and practice before enabling those modes for paying players.

## Where we are

* The recommended debug configuration is [Auto 5 with Personal RGB](camera_settings.md). Auto 2 is the rollback. CameraX keeps the latest frame. `VideoLoop` follows the board in grayscale and requests fresh color inference when the view changes. Personal finds tips. ShaftNet compares aligned before and after images for a changed shaft. The tracker confirms arrivals, guards player changes and can offer a [Miss correction](miss_review.md). Saving clips is optional and separate from live scoring.
* The [verified pull review](verified_pull_trial.md) found seven immediate player changes with darts still visible in the Auto 7 run. The unsafe removal shortcut was shared across several modes. Keep the newer verification. Evaluate useful Auto 6/7 detection ideas separately with that protection in place.
* In the [Personal RGB session](personal_rgb_recovery.md), 55 selected phone inputs agreed with desktop tip detections. First detection to callback was 462 ms median and 874 ms at the 90th percentile. A side change during removal still stranded a visit. The later recovery changes need live verification. Neither these timings nor validation AP measure complete gameplay.
* The Kaggle retry trains the single-image detector. Keep the same tracker, shaft models and settings when comparing its best checkpoint with Personal RGB v1. Preserve v1 if the candidate regresses on either camera side, hidden tips or false scores.
* `DetectionOptions.candidatePresent` requires a debuggable app. Personal RGB and both shaft assets are in the debug source set. A release build currently selects Standard. A debug result cannot qualify the store build.

## Proposed acceptance tests

Use the signed release candidate on at least three Android phones of different performance levels, two boards, both sides and five dart sets. Include unfamiliar darts, short and long points, different lighting, tightly grouped darts and real two-player games. Reserve entire new sessions before tuning. Collect at least 3,000 independently reviewed throws and 1,000 handovers in total. Keep a separate stress suite for rare failures. Report counts and uncertainty by phone, side and dart type. Mark small or untested groups as unverified.

| Player outcome | Proposed threshold | Measurement |
|---|---|---|
| Correct first score | At least 98% overall and 95% per supported setup | Count the first accepted result before any edit. Require the exact segment, multiplier and player. A missed throw fails. Report unsupported events such as bounce-outs separately. |
| Uninterrupted visits | At least 95% | All darts correct, in order, no extra scores, manual fixes, recovery or wrong player. Include short visits, busts and checkouts. |
| Safe handover | Zero premature switches, wrong-player scores or double advances in 1,000 handovers | Include pulling two and leaving one, a hand obscuring the board, a side change and a fast next throw. Any such failure blocks release pending a fix and retest. |
| Clear-board response | At least 99% automatic within 1.5 s | Time from the first unobstructed empty view to the correct next player when the game should advance. Count stalls. Track edits and pauses separately. |
| Speed | Median at most 500 ms and 90th percentile at most 900 ms | Time from visible impact to the correct score on screen. Report the unscored count alongside latency. Measure again after 30 minutes. |
| False scores and recovery | Zero phantom scores during a 30-minute no-throw stress test per phone, zero unrecoverable stalls | Include hands, changing light, camera bumps and partial pulls. Verify rescan, correction, undo and keypad fallback without losing the leg. |

Use an observer or synchronized video as ground truth, including throws the detector missed. Log the first visible impact, camera frame, detector result, tracker decision, game acceptance, displayed score and player transition against one time base. Record rejection reasons and later edits separately. A callback can be rejected by the game. A correction count misses errors players tolerated. The independent visit metric matters because errors compound across three throws.

## Work in order

1. **Build a repeatable game review.** Extend the existing visit audit with throw IDs, game acceptance, handover times and review labels. Start with the camera-settings APK on the same settings as v1. Reproduce the cropped rim and side-change cases. Fix premature changes and lost next throws before adjusting detection speed.
2. **Replay the video evidence.** The private 30 December index has 136 Auto 6 clips from three sessions. Of 124 with at least 250 ms before and 400 ms after the trigger, 71 have no interruption flag and 53 include one. Twelve more have partial context. Across the 2,553 frame entries there are 2,320 distinct session/frame IDs. Group overlapping windows. Trigger time can differ from impact. Label real arrivals, occlusion, hand, pull, camera motion and idle. Check hidden tips against a known contact before accepting a label. Some associated photos were used for training, so these clips are development material.
3. **Test one change at a time.** Compare v1 and the recovered-run candidate on identical inputs, including CPU/GPU agreement. Then hold weights fixed and test a short sequence of aligned frames around impact. Compare tip-only, current shaft assistance and multi-frame evidence on hidden recoveries, false additions, wire changes and delay. Run proposed changes in observation mode first. Collect new continuous games for missed triggers and independent evaluation. Train a sequence model only if reviewed examples cover the failure cases and simpler tracking still falls short.
4. **Reduce player effort.** Give actionable setup feedback on board margin, motion and lighting. Check CPU/GPU agreement and sustained speed before recommending camera scoring. Show Ready, Reacquiring and Waiting for removal when useful. Keep one-tap editing, confirmed board recovery and free keypad play. Keep automatic Miss edits off pending live evidence. Hide numbered experiments and raw tuning controls from paying players.
5. **Qualify the actual store build.** Select and package only the validated models after reviewing their provenance and distribution rights. Test the production detector selection, fallback and on-device performance with diagnostics off. Exercise sign-in, three free camera games, denied permissions, interrupted setup, resume, monthly/yearly purchase, restore and subscription expiry using test accounts. Avoid charging a trial for failed setup. Confirm photo and clip capture are opt-in, update the README and privacy descriptions to match the build, and test a closed release before wider rollout.

For comparison, Dartsmind describes [continuous video analysis and device speed checks](https://www.dartsmind.com/index.php/faq/) and [single-phone and optional dual-camera play](https://www.dartsmind.com/). Its internal tracking and training design are unknown. Compare the apps with the same phone, board, lighting, dart sets and alternating equivalent games. Record corrections, missed throws, delays and handovers with the same rules. Prioritize a dependable single phone first.
