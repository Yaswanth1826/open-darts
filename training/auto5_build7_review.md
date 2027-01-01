# Build 7 camera scoring review

Build 8 includes these fixes. The existing Build 7 APK still behaves as described in the middle column. Model files and the normal tip confidence threshold are unchanged.

| Case | What went wrong | What the replay checks now |
|---|---|---|
| A hidden single 20 | Two shaft estimates agreed on the wide flight at the single 12 end. | Reject the flight when the opposite shaft direction and the changed pixels contradict it. Leave the slot open until the exposed tip shows S20. |
| A single 10 beside a 15 | The model repeatedly marked both the tip and a point on the barrel. This used two slots for S3 and S10. | Require shaft shape and a second orientation of the same model to identify the duplicate. Count S10 once. A real S17 can still fill the last slot. |
| A hidden 12 recorded as 5 | In the most likely visit, a weak shaft estimate for 12 failed its threshold. Two weak tip readings for 5 and 20 then competed for the last slot. The tracker accepted 5. | Keep that slot open while both marks compete. A single clear tip must settle across fresh frames. An established close reveal can still count. |
| Two visible tips close together, including D20 | The three-frame check needed 6 mm of separation and 2 mm of wire clearance. A close pair could wait for ten sightings when the camera saw little change. | In the same scoring area, require two tips at confidence 0.80 or higher, at least 3.5 mm apart, with the original tip stable within 1.5 mm. Require at least 1 mm clearance and account for board movement. Three fresh stable views can now confirm the second score. |

The two photo-backed Build 7 cases were reconstructed using saved images, model readings and repeated views where frames were missing. The second session had 213 accepted game scores. The old log did not record manual edits. The player confirmed changing 5 to 12, but only the conflicting readings are available for replay. The clear 12 used to check recovery was simulated. The new debug log records the original and corrected scores even with photo collection off.

The close D20 report has no confirmed recording. A real earlier photo shows two S6 tips about 5 mm apart. Repeating that view three times with the first dart already scored previously gave no second score. It now gives S6. The D20 tests use synthetic tip positions on both camera sides. A single moving mark or a score inferred solely from proximity cannot establish a second visible tip. If the detector only resolves one point, two scores are still not guaranteed.

## Regression checks

The local run passed 417 core, 297 Android JVM and 66 Python tests. The historical replays also covered throw order, the hidden 7 and 5, single 3, final 6 and both bull-off sequences.

| Comparison with the original tracker | Cases | Changed first scores |
|---|---:|---|
| Saved photos and aligned camera views | 3,440 | Two views withheld a false S12, three gave S10 without the extra S3, one gained the second S6. |
| Regular, delayed tip and idle camera movement | 1,573 | None. |
| Simulated primary detector dropout | 712 | One incorrect S5 became an unanswered throw. Its true score was S1. |

These are replay cases. Multiple cases can describe the same throw. No previously correct labeled case changed. The regular development set still has two missed darts and one wrong score among 165 original positive cases, and one false score among 217 negatives.

Run the Kotlin camera and tracker tests with `gradlew.bat -Dreplay.mode=none :core:jvmTest :app:testDebugUnitTest`. Run the log audit with `python training/audit_auto_visits.py PATH` using one log file or its enclosing session folder. Keep personal sessions and replay outputs private.

## Build 8 phone checks

Start a camera X01 leg with Build 8. **Auto-correct scores from video** starts enabled in the game menu. You can leave photo collection off. Repeat the checks on both camera sides.

- Try singles beside a double, treble and sector wire. Leave the dart in place for two seconds. If the first score changes, check the physical tip against the new score, the marker, the remaining total and the dart count. A wrong correction matters even if you immediately revert it.
- If an automatic edit appears, tap **Keep** with the original score before your next throw. The old score and marker should return without removing a dart. Repeat with a manual edit and check that the camera respects it.
- Try a normal third dart near a wire. Check that the total and spoken visit update before the pull. A change that would cause a bust, checkout or opening double should require confirmation. Try switching automatic edits off in the menu.
- During a review, throw the next dart quickly or pull the darts. The previous score should stay put. Check that the next player starts with an empty visit.

- Throw two D20s side by side, including one pair near the inner wire. Both tips should be visible. Expect two 40s. Leave both darts in place, then pull only one. Neither action should add another score. Repeat with just one D20 and a passing hand.
- Throw overlapping darts in 12, 7 and 5. If the tip is hidden and the evidence conflicts, the app should wait. Remove the front dart and check that the newly exposed dart scores once. Check that the right player keeps the turn.
- Check one 10 beside a 15, with the flight crossing 3. A third dart must still score. Repeat the single 3, final 6 and bull-off tests in the [phone checklist](build7_phone_test.md).

Use fresh games for the [release criteria](auto5_build5.md#release-decision). Replays of saved views cannot establish live accuracy, timing or the number of unrecorded misses.
