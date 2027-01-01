# Build 5 camera scoring

31 December 2026

The [Build 5 game review](auto5_build5_review.md) covers the two subsequently reproduced failures and the targeted patch.

**Decision. Freeze the four model files and the Auto 5 configuration for qualification.** The next milestone is a release decision. Keep testing the same candidate while it passes. Reopen development for a reproduced failure, a missed acceptance target or a distribution blocker. Keep the failed case as a regression and repeat the affected qualification on fresh sessions. Do not count the tuning sessions toward release.

## Two-player Build 4 review

The log covers one camera side. It records 49 accepted game scores, two bull-off readings, 19 automatic pull callbacks including the bull-off, two retries and one photo tagged as a manually added S5. Of the 17 game pulls, 16 switched player and the last stayed on player 0. Median delay from first detection to game acceptance was 433 ms, p90 776 ms. There were 87 alignment interruptions and one frame gap. The saved files lack continuous video and independent timings. These counts cannot establish a full-game accuracy or safety rate.

| Visit | What happened | Evidence from the exposed view |
|---|---|---|
| 16:51, S7 | The adjacent shaft estimate was weak. A subsequent probe showed a possible second tip at confidence 0.087. Three darts were visible while the game had two. The third score came only after the player moved a dart. | CPU replay at 16:51:23 found a tip with confidence 0.83, about 6.3 mm from the first S7. The hand is still visible. |
| 16:52, S5 | The app recorded Miss and S5. A close shaft estimate at 16:52:19 preceded loss of alignment. The player later added S5. | CPU replay at 16:52:24 found a tip at confidence 0.90 about 4.3 mm from the recorded S5. |

Both displacements are inside the 8 mm same-dart radius. Build 4 could recover two simultaneous, separate marks. Here a single nearby reading replaced another. Missing per-frame phone outputs prevent certainty about each individual match.

All 24 saved probes decoded consistently with the recorded phone tensors. Desktop inference reproduced all nine saved shaft locations within 0.001 mm. At the 0.35 tip threshold, 23 of 24 frames matched within five pixels. The one difference was a weak adjacent mark near S2 at 16:54:51 (phone 0.358, CPU 0.338). Both strong marks agreed and the tracker added no score for the weak one.

## Build 5 behavior

A weak shaft observation alone cannot award a score. When a strong front contact is still visible, keep local evidence for a new shaft for at most 12 seconds. Require persistent new pixels, disappearance of part of the old contact, the same board pose, and two fresh high-confidence tip readings 100 to 1100 ms apart. They must be 3.5 to 8 mm from the original, within 3 mm of the shaft estimate, stable within 1.5 mm and agree on the score away from a wire. The score comes from the exposed tip. Keep the original anchor and the normal duplicate radius. If a distinct throw intervened, pass its order to the existing game checks. A fully hidden tip, a very brief reveal or an unobserved shaft can still require an edit.

Reconstruction used aligned images, desktop Personal readings, the recorded S7 shaft input and the logged S5 estimate with nearby images as proxies. We simulated poses and repeated the exposed views for confirmation. Each reconstruction recovered one additional tip. A second S5 check used two different exposed photos with the interval compressed to 700 ms and a desktop full-board shaft inference across the earlier saved frames. It also recovered one S5. These are development checks. Verify on a phone by pulling only the front dart and leaving the exposed tip in place. Check the original score, the single new score, the next dart and the final handover. Repeat on both sides, including groups at other numbers, no second dart, a moving hand, realignment, Back, edits, a fast repeat at the same spot and checkout.

In debug logs, match `auto5 close shaft` and `auto5 close reveal` to the subsequent game decision. A hint or a tracker confirmation alone cannot establish that the game accepted the score. Run `python training/audit_auto_visits.py SESSION --timeline PRIVATE.jsonl` with the fresh log and Training folder. Keep captures and reviews private.

### First phone check

Start a two-player X01 game well away from checkout. Confirm Build 5 and Auto 5 in Settings. Use a stationary phone and record the actual dart order independently. Repeat the checks with the camera on the other side. During each partial pull, move your hand clear and leave the exposed dart untouched for at least a second.

| Action | Expected result |
|---|---|
| Put two darts in S7 with the second hidden behind the first. Remove only the front dart. | The visit shows S7, S7 for 14. If both were already counted, the total stays 14. The same player can still throw the third dart. |
| Repeat the S7 pair and throw a distinct S20 before removing the front dart. | The visit shows S7, S7, S20 for 34 in that order. S20 stays in the third slot. |
| Start with a visible Miss on the surround, then put two darts in S5. Pull only the front S5. | The visit shows Miss, S5, S5 for 10. The player stays the same while darts remain. |
| With only one S7, pass a hand in front and move it away. | The score stays at one S7. |
| After a completed visit, clear all darts and place the next player's first dart near the old S7. | There is exactly one handover and the new player's dart counts once. |

If anything differs, keep the time, the actual order and the displayed visit before editing. A repeated failure with that evidence is a reason to reopen the candidate.

### Regression results

The four development suites reuse photos. On the original paired inputs, the verified tracker scored 162 of 165 correctly and rejected 216 of 217 negatives. On delayed tips, it scored 99 of 103 correctly and rejected all 170 negatives. With all new tip readings artificially suppressed, temporal recovery alone scored 93 of 165 originals correctly, missed 70 and gave two other results. The idle camera-shift check rejected 382 of 382. Full occlusion remains a limitation. No new weights were trained.

## Package

The debug APK reports version 0.1.0-debug.5, code 5. Settings shows Auto 5 (Personal RGB v2). Old detector and accuracy-first preferences cannot select another model or disable shaft analysis. GPU parity and CPU execution use the same weights. Manual scoring and alignment remain available. Release uses the same four assets with debug logging off. See the [build requirements](../README.md#camera-model-files). Check provenance, redistribution rights, signing and private asset provisioning before distribution.

## Release decision

Use the [Premium acceptance plan](premium_release_plan.md) on a signed candidate. Keep a separate observer or synchronized video. Include untriggered throws and align first scores to their physical throws before any correction. Score a newly exposed dart from first visibility. Keep an independent record of wrong-player events and order. The app log alone cannot supply this.

Run `python training/check_camera_release.py PRIVATE_REVIEWS.jsonl` for a single build. One line per independently reviewed visit or continuous no-throw test. These are illustrative rows.

~~~json
{"kind":"visit","id":"leg1-visit1","build":"rc-hash","phone":"a","board":"b","side":"left","darts":"set1","expected":["S7","S7","S5"],"first":["S7",null,"S5"],"ms":[410,null,520],"extra":false,"intervention":true,"unsafe":false,"stalled":false,"clear_ms":890}
{"kind":"idle","id":"idle1","build":"rc-hash","phone":"a","minutes":30,"phantoms":0,"stalled":false}
~~~

* Use S1 through S20, D or T with a number, 25, 50, or Miss. A missing reading is null. Record any wrong-player score as unsafe and that throw's correct-player reading as null. Use ms for visible impact to correct display, null for unscored or wrong results. Use extra for duplicates or phantoms, intervention for edits, recovery or a wrong order, unsafe for any premature or double advance or wrong player, and stalled for unrecoverable stalls.
* Use clear_ms for the automatic switch delay from the first unobstructed empty view, -1 for a required switch that did not happen automatically, null only if no switch was due. A setup groups phone, board, side and dart set.
* The check requires at least 3,000 throws and 1,000 handovers, three phones, both sides, two boards and five dart sets. First score accuracy must reach 98% overall and 95% per setup, clean visits 95%, and automatic handovers within 1.5 seconds 99%. Median and p90 display delays must be at most 500 and 900 ms. Any unsafe event, unrecoverable stall or false score in the 30-minute idle trial per phone blocks release.
* Exit zero covers the numerical criteria only. Review sample size and uncertainty by setup, unseen darts, stress cases, sustained performance, permissions, purchases, saved legs, privacy and every supported game mode separately. No store release until those checks also pass.
