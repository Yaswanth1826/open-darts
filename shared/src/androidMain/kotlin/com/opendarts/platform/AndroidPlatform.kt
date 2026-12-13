package com.opendarts.platform

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import com.opendarts.session.MatchDb
import com.opendarts.session.MatchStorage
import com.opendarts.ui.camera.AndroidDebugCapture
import com.opendarts.ui.camera.AndroidDetectors
import com.opendarts.ui.camera.AndroidTrainingCollector
import com.opendarts.ui.camera.DebugCapture
import com.opendarts.ui.camera.TrainingCollector
import com.opendarts.ui.common.AndroidAnnouncer
import com.opendarts.ui.common.Announcer
import com.opendarts.ui.common.SoundSetting

/** The phone services on Android: SharedPreferences, the SQLite database, the assets, text-to-speech and the camera. */
class AndroidPlatform private constructor(context: Context) : Platform {
    private val app = context.applicationContext

    override fun store(name: String): KeyValueStore = AndroidKeyValueStore(app.getSharedPreferences(name, Context.MODE_PRIVATE))

    override val matches: MatchStorage by lazy { MatchDb(app) }

    override val isDebugBuild = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    override val appVersion: String = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()

    override fun noticeText(): String =
        runCatching { app.assets.open("NOTICE.txt").bufferedReader().use { it.readText() } }.getOrDefault("Notices could not be loaded.")

    override fun openUrl(url: String) {
        app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun shareText(text: String, subject: String?) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        if (subject != null) send.putExtra(Intent.EXTRA_SUBJECT, subject)
        app.startActivity(Intent.createChooser(send, if (subject != null) "Export" else null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun newAnnouncer(): Announcer = AndroidAnnouncer(app, store(SoundSetting.FILE))

    override var trainingPhotos: Boolean
        get() = store("training").getBoolean("enabled", isDebugBuild)
        set(value) = store("training").putBoolean("enabled", value)

    override fun newTrainingCollector(): TrainingCollector = AndroidTrainingCollector(app, this)

    override fun newDebugCapture(): DebugCapture? = AndroidDebugCapture(app)

    override val detectors: DetectorSource by lazy { AndroidDetectors(app, this) }

    override val hasCamera = true

    companion object {
        private var instance: AndroidPlatform? = null

        /** One platform for the whole app, so the history database and its cache exist once. */
        @Synchronized
        fun of(context: Context): AndroidPlatform = instance?.takeIf { it.app === context.applicationContext }
            ?: AndroidPlatform(context).also { instance = it }
    }
}
