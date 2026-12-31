# Auto 5 Build 4 field notes

31 December 2026 · Android debug · Personal RGB v2

Install **Open-Darts-Build-4-Personal-v2.apk** over the previous debug build. In **Settings → Camera scoring → Next camera game**, check for **Build 4** and **Auto 5 (Personal RGB v2)**. The footer should show **0.1.0-debug.4**. Start a new camera game to use the selected settings. The six model files are unchanged from the [previous trial](auto5_dec30.md).

## What Build 3 recorded

The two sessions on 31 December covered both camera orientations. The log shows 90 accepted scores, 31 automatic clears, one automatic retry and no manual clears. All 31 saved clear photos look empty. Both sessions used a single player. The median delay from the first detected mark to score acceptance was 453 ms and the 90th percentile was 740 ms. These timings exclude the interval before the camera first saw the dart. Saved photos cannot establish how many throws the camera missed.

### A hidden second dart at 10:48

Visit 26 was recorded as **T16 → S7 → S16** for 71. A shaft appeared behind T16 before S7 landed. Its weak reading of 11.71 fell below the normal threshold of 12. The S16 tip became visible during retrieval. The images support **T16 → S16 → S7**, also 71. Order matters if dart two would finish the game or bust the visit.

Build 4 retains the time and a small sample of changed pixels for up to 12 seconds. The score still requires a separately confirmed tip. The shaft direction, remaining pixels, camera position, visible companion dart, score region and timing must agree before the app can reorder two throws. A reconstruction with the saved images and shaft output recovered the earlier time. It used simulated camera alignment and tip observations because the entire video was unavailable.

Only an open three-dart visit with two uninterrupted camera scores is eligible. A manual correction takes priority. The app leaves completed turns alone, including cases where the visible dart has already ended the game. If the revealed second dart itself ends the game or causes a bust, the third throw is void.

### A miss at the edge at 10:42

The saved frame shows a hand near a dart at the bottom edge. The photos leave open whether the dart was still in the board. Auto 5 now requires three fresh readings and at least 350 ms of evidence for a mark at least 190 mm from the centre and within 1% of the shorter frame dimension from an edge. The last three readings must settle within 1.5 mm. A genuine distant miss may take an extra look to score. Other regions keep their existing thresholds.

## Verification

- The four replay sets matched Build 3 on score, confirmation look and model requests for all 712 ordinary, 479 delayed-tip, 712 dropout and 382 idle-shift cases. The sets reuse images. They measure regressions, and some underlying cases still score incorrectly or go undetected.
- Simulated visits cover manual edits, saving and restoring, checkout, bust and a repeated target. A two-player test interrupts alignment during partial removal and checks for exactly one change of player after the final dart leaves.
- The camera now reuses reference samples during board alignment. A desktop JVM benchmark of 17 frames with simulated movement measured a median of 10.15 ms with caching and 15.08 ms without it across 41 runs. Both produced identical corners, views and errors. Phone latency needs a live measurement.

## Next live check

Play a two-player leg. Leave one dart in while removing the others, briefly obscure the camera, then remove the last dart. Verify that only the last removal advances the player and that a new throw at the same spot scores once. Try overlapping tips and a high miss near the edge. For a disputed visit, save the log, the throw order observed in person and the surrounding camera frames. Look for `auto5 order`, `auto5 game` and `auto5 pull callback` in the log.
