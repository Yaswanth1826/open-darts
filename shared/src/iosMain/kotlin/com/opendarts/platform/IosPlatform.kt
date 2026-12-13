package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import com.opendarts.geometry.Point
import com.opendarts.session.InMemoryMatchStorage
import com.opendarts.session.MatchStorage
import com.opendarts.session.SoundEffect
import com.opendarts.ui.camera.DartFix
import com.opendarts.ui.camera.DebugCapture
import com.opendarts.ui.camera.TrainingCollector
import com.opendarts.ui.common.Announcer
import com.opendarts.vision.ml.ColorFrame
import platform.Foundation.NSBundle
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication

/**
 * The iOS side of [Platform]. Real: settings (UserDefaults), opening links, sharing text, the app version.
 * STUBS: game storage (in memory, so games are lost on exit), sounds (silent), the camera and its detector (none),
 * the notices text. HANDOFF.md ("iOS milestone 1") lists what a real implementation needs.
 */
class IosPlatform private constructor() : Platform {
    private val stores = HashMap<String, KeyValueStore>()

    override fun store(name: String): KeyValueStore = stores.getOrPut(name) { IosKeyValueStore(name) }

    override val matches: MatchStorage = InMemoryMatchStorage()

    override val isDebugBuild = false

    override val appVersion: String =
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "0"

    override fun noticeText(): String = "Open Darts is open source. Licences: see the project page."

    override fun openUrl(url: String) {
        val target = NSURL.URLWithString(url) ?: return
        UIApplication.sharedApplication.openURL(target, emptyMap<Any?, Any>(), null)
    }

    override fun shareText(text: String, subject: String?) {
        val sheet = UIActivityViewController(activityItems = listOf(text), applicationActivities = null)
        UIApplication.sharedApplication.keyWindow?.rootViewController?.presentViewController(sheet, animated = true, completion = null)
    }

    override fun newAnnouncer(): Announcer = SilentAnnouncer()

    override var trainingPhotos = false

    override fun newTrainingCollector(): TrainingCollector = NoTrainingCollector()

    override fun newDebugCapture(): DebugCapture? = null

    override val detectors: DetectorSource = NoDetectors

    override val hasCamera = false

    companion object {
        /** One instance for the whole app: the game list is cached against it. */
        val shared: IosPlatform by lazy { IosPlatform() }
    }
}

/** STUB: no sound yet (needs AVSpeechSynthesizer and a beep). */
private class SilentAnnouncer : Announcer {
    override val enabled = false
    override fun toggle() {}
    override fun dart() {}
    override fun effect(effect: SoundEffect) {}
    override fun say(text: String) {}
    override fun sayNext(text: String) {}
    override fun release() {}
}

/** STUB: no photo collection on iOS. */
private class NoTrainingCollector : TrainingCollector {
    override var enabled = false
    override fun count() = 0
    override fun save(frame: ColorFrame, corners: List<Point>, darts: List<Point>, note: String, fix: DartFix?, timing: String?, onSaved: (Int) -> Unit) = onSaved(-1)
    override fun clear(onDone: () -> Unit) = onDone()
    override fun release() {}
}
