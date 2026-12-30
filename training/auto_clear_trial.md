# Auto 5 board clearing trial

30 December 2026 · Android debug · Personal RGB v1

## What happened on the phone

The afternoon log from 16:57 to 17:39 recorded 121 automatic pull callbacks and three manual clear commands. These counts include resets and callbacks with zero hits. They cannot establish how many player changes were correct or how often the button appeared. The 292 accepted throws took a median 428 ms and P90 737 ms from the first detected mark to game acceptance. All 311 scoring frames used the direct view. All 517 video interruptions reported lost alignment. The log lacks the original images.

| Manual clear | Evidence before the tap |
|---|---|
| 17:23:25 | An ignored mark was followed by a new S20. Empty checks lacked a reference. The game moved to the next player without a pull callback. The old S20 remained in the tracker alongside two T20s. |
| 17:27:48 | Two counted tips remained across a player change. The camera recorded an S8 for the new player and held three positions. Later blank checks still lacked an empty reference. |
| 17:35:11 | Three Miss readings just outside the doubles ring shared the same first frame. The view matched empty closely, but the disappearance measurement stayed at 6–8 against a minimum of 9. One later accepted view did not confirm a pull. The log cannot distinguish three real contacts from repeated marks. |

The previous app did not log NEXT taps. Manual advancement is one way for the player to change without a pull callback. A camera move or loss of calibration with only ignored marks could erase both empty images. The photos needed to reproduce these particular incidents were not saved.

## What changed

* On **NEXT**, Auto 5 retires the previous player's counted tracks, drops pending arrivals and invalidates queued deliveries. Darts still visible remain matched as ignored marks. This does not certify that the board is empty or trigger another player change.
* When the view is lost without counted darts, keep the last empty image in reserve. A new clean baseline can replace it. If a throw arrives first, reuse it only when all four corners return within five camera pixels. Avoid learning a baseline while ignored tracks remain.
* Ordinary clears still need two fresh, calm, verified views. If all scored points are outside the doubles and the latest empty view matches closely, a separate check can find a thin shaft against lettering. It requires stable camera corners, a visible change near each contact against both empty images, little remaining structure and three consecutive fresh confirmations. This path cannot authorize the fast same-spot exception. Motion, held detections and pending arrivals still block clearing.
* Ask for another BoardNet measurement after two rejected visual checks. Wait for at least four rejections spanning 1.5 seconds before showing **Board empty?**. Verification continues while the button is visible. An accepted check dismisses the prompt. No timer advances the turn. The game menu retains the immediate confirmed fallback.

## How to check it

Use the [recommended settings](camera_settings.md). Start with an empty board and leave a margin around the doubles. Try both camera sides. Remove two darts and pause with one remaining, then remove the last dart. Verify a single player change. Repeat with a rim miss, an edited dart, a camera nudge and a quick next throw. Press NEXT once while old darts are visible, remove them and verify that the next player can score all three without a second advance. If the camera remains stuck, check the scores and remove every dart before confirming a manual clear.

Keep the log. Camera photos are optional and help distinguish a true miss from multiple marks. The visit audit now separates `clear_help`, `manual_next`, `manual_clear` and `pull` in the timeline. Look for `method=CONTACT` on a verified thin rim pull. Record the actual board state and player independently.

## Offline evidence

The 29 December 21:43:32 rim miss was gone from the reviewed image at 21:43:38. With the 21:43:29 baseline, the old broad comparison reported zero removed pixels and refused the clear. The revised contact check passed this isolated image. To reproduce, run `training/replay_relocation.py` with the three JPEGs ending in `214329-594`, `214332-226` and `214338-764`, the core JVM jar and Kotlin standard library. The single photo does not exercise the three-look timing.

A synthetic check at the three logged 17:34:53–54 positions painted two bright samples per mark on the half-resolution grid. The isolated check blocked three, two and one remaining marks and accepted the blank with six removed samples. This exercises the geometry and low-change threshold. The original pixels are unknown.

Across 1,228 exploratory comparisons against earlier same-session snapshots, that was the only decision change. Two of 851 occupied images still passed the isolated visual check. The remaining comparisons included hands and imperfect references. The existing curated snapshot replay passed all 221 evaluable clear images, blocked 21 of 22 occupied images and blocked all eight obscured images. The archived paired checks still passed 15 comparable clear pairs and blocked both occupied pairs. On the camera-side change, the visual check allowed 12 of 15 clear images and blocked all 14 occupied images. These development sets overlap.

The 712 ordinary and 479 simulated late-tip [scoring replays](tip_reveal.md) reproduced the prior results byte for byte, including two ordinary false scores. The [Personal v2 comparison](personal_rgb_recovery.md) is separate. No phone improvement or release readiness has been established.
