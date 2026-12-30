# Auto 5 late Miss review

The camera can give a better location for a tip already on the board. Matching a known tip previously suppressed another throw without changing the displayed hit. The legacy hand-moved event is separate and the verified tracker bypasses it. This trial uses the existing Auto 5 video detections and Personal RGB v1. It does not change model weights, require another inference pass, wait before initial scoring or change pull verification.

## Player controls

Start Auto 5. The default is a tap to confirm. If an isolated recent Miss consistently reads as a double, the camera can offer **Miss → D-4?**. Tap only if that was the original score. An unanswered offer leaves the score alone. A pause, hand, visible motion, unreliable view or ambiguity can prevent a suggestion entirely. If you expose a hidden point, let the view settle again and check the number. Use the existing score editor for any disputed call.

For an X01 trial, open the in-game menu before throwing and enable **Auto-correct new misses to doubles**. This option starts off on each new camera screen. **Keep Miss** reverses an automatic correction without deleting the dart. Use it before another throw, opening the score editor, changing the setting, pausing the camera or leaving the visit. The normal score editor remains available.

## Rules under test

* Watch the latest newly scored camera Miss within 5 mm outside the double ring, away from sector boundaries. The throw has to be identified by its original first-seen timestamp and precise board position. Earlier throws are never searched by nearest score.
* A possible replacement must be the double in the same sector within 7 mm of the original contact. Require three fresh agreeing looks spanning at least 500 ms, confidence at least 0.75, scatter at most 1.5 mm and at least 1 mm clearance from wires, accounting for calibration uncertainty. Stop after seven seconds. Reject evidence older than 1.5 seconds at the UI.
* Require each tracked dart to have a separate matched tip. A neighbour within 25 mm, a new pending throw, an ignored mark, another landing, removal or explicit reset cancels review. Cached, occluded or moving views never vote. A break in visibility or detected activity rules out automatic changes for that throw.
* Automatic changes require four strong looks spanning at least 800 ms in the first 3.5 seconds, confidence at least 0.82, at most 6 mm displacement, and at least 2.2 mm wire clearance or 1.5 times the estimated calibration uncertainty, whichever is larger. The X01 player must be in, still throwing and have at least two points remaining after the edit. Opening the score editor, a manual change, undo, a camera pause or a handover invalidates the proposal.
* A correction uses the normal game edit and replay path. The display and session trace move to the corrected contact. The physical track stays anchored within its existing match radius. An extra throw is never emitted by this check.

## Evidence and limits

Of 108 archived reviewed Miss captures with stored camera positions, 31 fell within the outside band and 26 also lacked a neighbour within 25 mm. Two nearby reviewed doubles illustrate the tradeoff. The D2 example had another tracked mark roughly 8 mm away. The D10 example lay about 1.3 mm inside the outer wire. The former should stay manual and the latter could qualify for a tap if later camera evidence agrees. The stills lack enough consecutive independent observations to estimate live correction precision.

In the two 29 December logs (verified pull and Personal RGB), 5 of 13 confirmed Miss events were in the 5 mm band. Three passed the sector boundary check using the rounded logged coordinates. Two had two existing darts. The corresponding reviewed captures at 21:43:56, 21:51:03 and 21:57:32 place those tips at 170.29, 172.53 and 174.18 mm from centre. All three are labelled outside. The one within 0.3 mm of the wire is especially sensitive to labelling and calibration error. These are useful cases to protect, with no evidence of a double to recover in those three frames.

The tracker and game integration test feeds synthetic detector readings through the Auto 5 tracker configuration. It checks that a late D-4 credits eight points once, a subsequent single 20 scores normally and the tracker has two darts.

Test genuine misses just outside a double, a hidden point becoming visible, an intervening hand, a camera swing, two nearby tips, a rapid next throw, a manual edit and a possible checkout. Verify no second throw, manual overwrite, accidental checkout or early player switch. In the debug log look for `miss review proposed`, `miss review applied` and `miss review reverted`. A proposed entry with `strong=true` means the video passed the stricter threshold even with automatic edits disabled. The game still has to allow the correction. Record the original throw location before moving anything. A physically displaced dart does not establish its original score. A camera can still miss a brief movement, which is why the automatic option starts off.
