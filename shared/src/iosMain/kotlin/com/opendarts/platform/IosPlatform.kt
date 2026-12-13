package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import com.opendarts.geometry.Point
import com.opendarts.session.MatchStorage
import com.opendarts.session.persistentMatchStorage
import com.opendarts.ui.camera.DartFix
import com.opendarts.ui.camera.DebugCapture
import com.opendarts.ui.camera.TrainingCollector
import com.opendarts.ui.common.Announcer
import com.opendarts.ui.common.IosAnnouncer
import com.opendarts.ui.common.SoundSetting
import com.opendarts.vision.ml.ColorFrame
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication

/**
 * The iOS side of [Platform]. Real: settings (UserDefaults), game storage (a snapshot file), opening links, sharing text, the app version,
 * the notices text, and, through the Swift bridges in [IosBridges], the camera, its detector and the sounds.
 * STUBS: the training collector and debug capture. HANDOFF.md ("iOS milestone 2") lists what is left.
 */
class IosPlatform private constructor() : Platform {
    private val stores = HashMap<String, KeyValueStore>()

    override fun store(name: String): KeyValueStore = stores.getOrPut(name) { IosKeyValueStore(name) }

    override val matches: MatchStorage = persistentMatchStorage(IosTextFile("matches.snapshot"))

    override val isDebugBuild = false

    override val appVersion: String =
        NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "0"

    override fun noticeText(): String = NSBundle.mainBundle.pathForResource("NOTICE", "txt")?.let { NSData.dataWithContentsOfFile(it)?.toByteArray()?.decodeToString() } ?: "Open Darts is open source. Licences: see the project page."

    override fun openUrl(url: String) {
        val target = NSURL.URLWithString(url) ?: return
        UIApplication.sharedApplication.openURL(target, emptyMap<Any?, Any>(), null)
    }

    override fun shareText(text: String, subject: String?) {
        val sheet = UIActivityViewController(activityItems = listOf(text), applicationActivities = null)
        UIApplication.sharedApplication.keyWindow?.rootViewController?.presentViewController(sheet, animated = true, completion = null)
    }

    override fun newAnnouncer(): Announcer = IosAnnouncer(store(SoundSetting.FILE))

    override var trainingPhotos = false

    override fun newTrainingCollector(): TrainingCollector = NoTrainingCollector()

    override fun newDebugCapture(): DebugCapture? = null

    override val detectors: DetectorSource = IosDetectors(store("opendarts_detector"))

    override val hasCamera: Boolean get() = IosBridges.camera != null

    companion object {
        /** One instance for the whole app: the game list is cached against it. */
        val shared: IosPlatform by lazy { IosPlatform() }
    }
}

/** STUB: no photo collection on iOS. */
private class NoTrainingCollector : TrainingCollector {
    override var enabled = false
    override fun count() = 0
    override fun save(frame: ColorFrame, corners: List<Point>, darts: List<Point>, note: String, fix: DartFix?, timing: String?, onSaved: (Int) -> Unit) = onSaved(-1)
    override fun clear(onDone: () -> Unit) = onDone()
    override fun release() {}
}
