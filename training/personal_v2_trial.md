# Personal RGB v2 and automatic board recovery

30 December 2026 · Android debug build · Auto 5

### Identify the installed build

The tip reveal, auto clear and first Personal v2 debug APKs all reported version 0.1.0, code 1. The first two contain the **Board empty?** button and its confirmation dialog. The Personal v2 APK omits both. Install **Open-Darts-Build-2-Personal-v2.apk** as an update and check for **Build 2** beside **Next camera game** under **Settings → Camera scoring**. The Settings footer shows 0.1.0-debug.2. The camera log now includes the version and build on each tracker startup line. Look at the latest startup when a file contains several sessions.

### Camera model

Use the [recommended camera settings](camera_settings.md). The camera report should say **Auto 5 (Personal RGB v2)**. Existing settings are preserved. In a private debug checkout put the folded Kaggle retry export `personal_rgb.tflite` in `app/src/debug/assets/personal_rgb_v2.tflite`. Its SHA-256 is `5e32b9f3ad8238df4aac692a280950b235946abb64b98f0b86a8b308ace42d22`. Keep the original `dartnet_personal.tflite` for Auto 2. Auto 5, Personal and the Personal side of Compare prefer v2. Release assets are unchanged.

## What players will see

* Remove the darts as usual. Auto 5 remeasures the board after two rejected checks and keeps trying in the background. Subsequent requests during a continuous rejection are spaced at least 2.5 seconds apart. No confirmation appears. Time alone never switches players.
* Ordinary clears take two fresh, settled views. Rim and camera movement checks need three. When a faint rim dart alternates between the ordinary and local checks, three valid views suffice. Motion or an unverified frame breaks the sequence.
* If a camera shift before a throw exposes numbers previously cropped out, only newly visible pixels outside the scoring area can be explained by the occupied image. This requires old padding in a 5 by 5 patch, a matching occupied pose, evidence at every recorded contact and all contacts inside the doubles. A covered contact or remaining dart can still hold the turn open.
* **NEXT** retires old positions. A verified pull of those darts releases the positions without passing another turn. **BACK** or **PREVIOUS** opens the previous visit for corrections before the next player's first throw. Tap the dart, correct it and tap **NEXT**.
* Camera recreation retains the last delivered positions and two small grayscale reference grids in session memory. Pending detections and blank votes start over. A pull during an edit waits for the editor to close. Leaving the match or restarting discards pending pulls.
* A weak additional mark less than 0.8 mm from a wire near a visible known dart needs stronger evidence on a still board. An impact or corroborating shaft reading can still count. An unclear, newly exposed tip can take longer or need an edit.

## Desktop checks

The [Kaggle comparison](personal_rgb_recovery.md) measured the detector separately. Both versions scored 142 of 151 held-out contacts correctly. The following development replays use the Kotlin tracker with repeated final images. A negative case expects silence. These results include synthetic changes and repeated views.

| Replay | Original | Masked tip | Deeper | No new score expected |
|---|---:|---:|---:|---:|
| Previous tracker and v1, ordinary | 162/165 | 145/165 | 155/165 | 215/217 |
| Updated tracker and v2, ordinary | 162/165 | 145/165 | 155/165 | 216/217 |
| Previous tracker and v1, late detections | 99/103 | 69/103 | 92/103 | 170/170 |
| Updated tracker and v2, late detections | 99/103 | 71/103 | 93/103 | 170/170 |

Two v2 readings on consecutive unchanged pictures of an obscured pair originally supplied an extra S7. The wire check eliminated both. One ordinary extra 25 remained in a crowded bull picture. No ground truth for the hidden point can be inferred from these detections alone.

On the recent reviewed snapshots, the visual check together with a desktop v2 tip veto at 0.35 accepted 221 of 221 clear images and blocked all 22 occupied and eight obscured images. In the older set the same comparison without camera poses accepted 73 of 74 clear images. Replaying the missed example with recorded corners and contacts accepted both clear views and blocked all three occupied views. This tests single images. The camera must still supply three eligible views after movement. In a broader set of 1,228 comparisons the isolated visual check still accepted two occupied images. These samples overlap and do not establish phone accuracy.

For reproduction use `training/prepare_auto5.py` with `--model app/src/debug/assets/personal_rgb_v2.tflite`, then `training/eval_auto5.py` with `--verified` and again with `--verified --late-tip`. For the camera shift use `training/replay_relocation.py` with the 28 December 2026 pictures ending in `230720-935`, `230754-211` and `230817-464`. The visit audit distinguishes `pull_retry` from a successful `pull` and from `manual_next`.

On a phone, check a partial pull, a thin rim miss, an edit during removal, rotation, and the next throw at the same target. Keep the whole doubles ring in view. The [earlier phone log](auto_clear_trial.md) lacks the pictures needed to reproduce its three manual clears exactly.
