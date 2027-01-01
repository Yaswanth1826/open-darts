# Open Darts • Build 7 phone checklist

Start with two people playing 301 or 501 with bull-off enabled. Try one leg with the phone to the left of the board and one to the right. Use the same lighting and darts for both. In **Settings → Camera scoring**, check **Build 7**, **Auto 5 (Personal RGB v2)** and **Recommended settings active**.

## First priority • bull-off

- [ ] Throw as soon as the board is ready. One dart gives one dot and one distance in millimetres beside the correct name. A passing hand adds nothing.
- [ ] Try two successive throws in the single 9 at different distances. Pull the first dart fully and move your hand clear. Its dot should disappear automatically, its distance should stay in the list and the next throw should give the other player a new measurement.
- [ ] Repeat near the same hole. Check a fast pull and a slow pull. Record any time you need **The dart is out**. Use it only when the board is physically empty. A retry should register once.
- [ ] Delete the current reading while the dart is still in place. The old dart should stay uncounted. Remove it and throw again for the same player.
- [ ] Delete an earlier player's result while another player's dart is in the board. The other distance should remain, and the missing player should throw again after removal.
- [ ] Check the closest player starts. The first regular visit has three free slots. No bull-off dot or score should carry into it.
- [ ] If camera measurements tie, check that only the tied players rethrow. Equal rounded labels can hide different measured distances. To test a tie on demand, use keypad bull-off and enter 25 for both players.

## First priority • scoring and player changes

Repeat the tricky groups on both camera sides. For hidden darts, remove only the front dart and move your hand clear. Leave the newly visible tip untouched for at least one second.

| Done | Try | Expected first result |
|---|---|---|
| [ ] | A single 3, then on a separate visit a single 6 as the last dart | Only S3, no extra S7. The final dart is S6, never S10. |
| [ ] | Two S7s with one hidden behind the other | S7, S7 for 14 after the reveal. If both were already seen, the total stays 14. The same player can still throw a third dart. |
| [ ] | Hidden S7 pair, then S20 before the reveal | S7, S7, S20 for 34 in that order. |
| [ ] | A visible miss in the surround and two overlapping S5s | Miss, S5, S5 for 10. |
| [ ] | One S7 with a hand briefly obscuring it, then two genuine quick throws | No phantom second 7. Both genuine throws count once. |
| [ ] | Pull two of three, pause, then remove the last dart | No early switch. One automatic change after the board clears, ideally within 1.5 seconds. The next player's first dart near the old spot counts once. |
| [ ] | Singles, doubles and trebles near wires, outer and inner bull | Exact segment and multiplier. Check 25 and 50 separately. |

## During ordinary games

- [ ] Check a bust, a checkout, scoring order and the saved result. Edit or undo a dart, then check the next score and player.
- [ ] Pause and resume mid-visit, rotate the phone and rescan with darts still visible. Scores stay intact without duplicates.
- [ ] Try light mode and dark mode. Check the 1× and 2× labels where available. Play a short Cricket and practice round.
- [ ] Recheck scoring after 30 minutes. Look for lag, heat, missing throws and errors as lighting changes. On an empty board, hands or camera movement alone should never produce a score.

## If something goes wrong

Before correcting the score, note the **time, camera side, player, actual throw order, first displayed result and any action needed**. Include missed throws even if the app logged nothing. A separate observer or synchronized video helps establish what actually happened.

Keep the Build 7 log and original photos separate from older runs. If enabled, photos are in `Pictures/OpenDarts/Training`. Optional **Save impact sequences** stores short grayscale bursts under `Download/OpenDarts/Sequences` on supported devices. These may show people in the camera view. Keep them private.

| Time | Side and player | Actual order | First displayed | What fixed it |
|---|---|---|---|---|
| | | | | |
| | | | | |
| | | | | |

If these checks pass, freeze camera tuning and move to the [signed release candidate checks](premium_release_plan.md#proposed-acceptance-tests). Count independent release sessions separately from this debug trial.
