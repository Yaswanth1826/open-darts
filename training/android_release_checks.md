# Android release checks

The Build 7 debug APK is the reference for the [phone scoring checks](build7_phone_test.md). Its default account is unlocked for testing. Use a signed release from a Play testing track to exercise the real trial and subscriptions.

## Before the Play test

1. Use Android SDK 36, Build Tools 36.0.0 and Java 17. Provide the [four camera files](../README.md#camera-model-files), the matching Firebase config and the upload key for a signed bundle. Set a new Play version code when uploading. Keep private files and signing details out of Git. The manual release workflow reads the base64-encoded Firebase config and upload key from `GOOGLE_SERVICES_JSON` and `UPLOAD_KEYSTORE_BASE64`, with `UPLOAD_KEYSTORE_PASSWORD`, `UPLOAD_KEY_ALIAS` and `UPLOAD_KEY_PASSWORD` for signing.
2. Run `./gradlew :core:jvmTest :app:testDebugUnitTest :app:bundleRelease :app:verifyReleasePageSizes` and `npm test` in `backend/functions`. Check the resulting AAB for 16 KB alignment. For a local release APK, use `zipalign -c -P 16 -v 4 path/to/app.apk`.
3. Deploy the updated `startCameraGame` and purchase verification code to the intended Firebase project before testing network retries. Older clients can still report usage without an ID. Only the updated server can recognize a retried ID. Review the matching changes to the hosted privacy and account deletion pages before publishing them.
4. Check that the Play signing certificate is registered for Google sign-in and that Firebase App Check accepts the Play install. Check the monthly and yearly base plans of `camera_scoring`, Play API access for verification, and the `play-rtdn` subscription notification route.

## Trial and subscription cases

Use a fresh license tester and a device with three free games available. A new account on a previously used device shares the device limit. Use [Google Play test payments](https://developer.android.com/google/play/billing/test).

| Action | Expected result |
| --- | --- |
| Deny camera permission, cancel setup, or switch to keypad before scoring | Three free games remain. |
| Resume the unscored camera match and land the first accepted dart | Two remain. Undo, restart and switching input keep that balance. |
| Start another game with a bull-off, delete a measured throw and rethrow | One remains. The measurement and subsequent match share one charge. |
| Start the last game offline with a known balance, score, resume and reconnect | Zero remain, even if the device retries. The current game stays usable after switching input. |
| Start a fourth camera match or rematch | The subscription prompt appears. Keypad scoring stays available. |
| Try a cancelled, declined or pending purchase | Access stays locked until a completed purchase passes server verification. Check the result again after resuming the app. |
| Buy each base plan with a test payment | Check the price, currency and period. Confirm server verification and acknowledgement. New camera games leave the trial balance unchanged. |
| Restore after reinstall, restore under another account, then retry with no network | Only the owner regains access. A connection error is distinct from an empty purchase list. |
| Cancel renewal, wait for expiry, and test refund or revocation | Check the entitlement after Play notifications and app resume. A paid period stays usable through its end unless revoked. |

## Device checks

Check `adb shell getconf PAGE_SIZE` for `16384` on an ARM64 phone. Follow the [Android page size guide](https://developer.android.com/guide/practices/page-sizes) and check a 4 KB phone too. Open the camera, play a bull-off and a full game, and review CPU and GPU operation, accuracy, latency and heat. The LiteRT native runtime changed while the four model files stayed the same. Check back navigation, system bar insets, rotation, camera permission prompts and both themes on Android 16.
