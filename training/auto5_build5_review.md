# Build 5 game review and targeted patch

The 31 December game used Personal RGB v2 with Auto 5 and the GPU. Zoom and far passes were off. The ordinary high-confidence scoring rule was the same in Builds 4 and 5. Neither reported event used the new hidden-tip recovery.

| Time | Recorded evidence | Change |
|---|---|---|
| 17:44:58 | The first picture shows a blurred dart moving toward the board. The tip model reported S7 at 0.87 and the local shaft agreed. The same video onset produced S3 at 0.89 only 412 ms later. The S7 was then absent for 27 looks. The player deleted S7. | Compare the first contact with a later half-resolution camera frame already collected during inference. Motion or a missing follow-up blocks an immediate score and requests a fresh look. |
| 17:48:35 | The model marked the blue flight in S10 at 0.83. The first T16 was obscured. Normal shaft review required all known tips to be accounted for. The player changed S10 to S6. Replaying the saved JPEG through the app warp and CPU model reproduced S10 at 0.837. | Check an isolated, compact vertical change in two orientations. A quarter-turned shaft crop must agree on the adjacent single with a vertically flipped Personal view. Only the Personal view supplies a new coordinate. The tracker needs matching corrections on two fresh frames. |

The first reconstruction used saved photos as proxies for video ticks. The second reused one post-impact photo because the next saved photo was empty. These produced one S3 and one S6. Some small synthetic shifts lost the agreement needed to correct S10. No score overrides depend on a particular board number. In a separate screen of 187 saved dart photos from Builds 3 to 5, only the reported S10 photo reached the extra Personal pass. These are development observations.

No model changes. Unselected zoom labels use white on the dark preview buttons in both themes. The selected label uses the theme's contrasting accent color.

Keep the [qualification plan](auto5_build5.md#release-decision). Include fast arrivals, end-on darts, two genuine fast throws and partial pulls in the phone checks. In debug logs compare `auto5 waiting for settled tip`, `auto5 compact review` and `auto5 corrected` with the following game decisions. Verify the first dart after editing a completed visit. At 17:48:50 the game rejected a D20 while the previous visit still had three scores. A manual Next followed. The log does not establish who threw that dart.
