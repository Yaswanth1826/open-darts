# Camera scoring during Personal v2 training

Use **Settings > Camera scoring > Use recommended settings** in the camera settings debug APK. When the card already says **Recommended settings active**, start a camera game. Existing installs on Auto 5 keep their saved switches. On a fresh install Standard remains selected until you choose a detector.

| Mode | When to use it |
| --- | --- |
| Auto 5 | Regular games with either camera side. Uses Personal RGB v1 in this build, video tracking, shaft scoring and verified removal. |
| Auto 2 | Return to the earlier Personal baseline for comparison if Auto 5 regresses. |
| Standard | Check the general detector. |
| Personal and Compare | Under Advanced camera settings. Personal runs without Auto. Compare uses Standard for scores and runs Personal alongside it, which costs time. |

Auto 3, 4, 6 and 7 are retired from the phone selector. This build reads their stored selections as Auto 5 when the necessary board and Personal assets are present. It keeps the old preference until you choose another mode or apply the recommendation. Earlier APKs remain available for reproducing historical trials. Auto 2 still uses its original Personal asset. The two shaft models with older names are dependencies of Auto 5.

The recommended button enables GPU acceleration and turns off higher precision, accuracy-first, close-pair zoom and far-miss. Accuracy-first bypasses shaft scoring. Auto 5 defaults to skipping zoom and far-miss unless explicitly set. The button leaves processor threads, photos, impact sequences and calibration alone. Leave impact sequences off for regular play. Save camera photos only when you want diagnostic captures on the phone.

## Stability checks

Keep [Miss review](miss_review.md) in confirmation mode for the first game. Try both sides, a partially hidden tip and a camera movement. Check the original score before accepting a suggestion. Leave one dart in while pulling the others. The player should remain the same. Clear all darts and verify the next player gets the first new throw. Use the existing [board recovery](personal_rgb_recovery.md) action only when the board is physically empty.

Keep the log and captures for each APK separate. Use the original phone files in a folder with one dartnet log.

```powershell
.\.venv-export\Scripts\python.exe -B training/audit_auto_visits.py PATH_TO_GAME_FOLDER
```

* An interruption can record a camera processing gap, failed alignment or both. Older logs report unknown causes. Multiple interruptions can occur during one retrieval. These counts alone do not measure missed darts.
* Review counts use the original first-seen timestamp. Strong camera evidence can be logged even with automatic correction off. Only confirmed and automatic entries indicate edits. Reverted counts an automatic correction undone with Keep Miss.
* Compare the first detection to score callback timings separately from physical impact latency. Track missed throws, incorrect player changes and blocked scoring directly from gameplay. Preserve the same settings for the first Personal v2 comparison.
