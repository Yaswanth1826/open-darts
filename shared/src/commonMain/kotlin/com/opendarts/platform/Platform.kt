package com.opendarts.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.opendarts.session.MatchStorage
import com.opendarts.ui.camera.DebugCapture
import com.opendarts.ui.camera.TrainingCollector
import com.opendarts.ui.common.Announcer

/**
 * What the shared code needs from the phone. Android and iOS each provide one; the shared screens never touch the
 * operating system directly. See HANDOFF.md ("iOS milestone 1") for which parts are real on which platform.
 */
interface Platform {
    /** The named settings file; the names and keys are part of the data the app has stored, so they never change. */
    fun store(name: String): KeyValueStore

    /** The finished games. */
    val matches: MatchStorage

    /** A developer build: test tools are shown and every plan is unlocked. */
    val isDebugBuild: Boolean

    val appVersion: String

    /** The open-source notices shown under Settings. */
    fun noticeText(): String

    fun openUrl(url: String)

    /** Offers [text] to other apps; [subject] titles it where that is possible (mail). */
    fun shareText(text: String, subject: String? = null)

    fun newAnnouncer(): Announcer

    /** Photos of a player's room are only saved when they choose so; developer builds collect by default. */
    var trainingPhotos: Boolean

    /** Photos of the board kept for training the detector, a developer feature. */
    fun newTrainingCollector(): TrainingCollector

    fun newDebugCapture(): DebugCapture?

    /** The dart detectors shipped in the app. */
    val detectors: DetectorSource

    /** Whether the camera and its detector exist on this platform. */
    val hasCamera: Boolean
}

val LocalPlatform = staticCompositionLocalOf<Platform?> { null }

/** The platform the screens run on: the one given by the app, else the default of the operating system. */
@Composable
fun currentPlatform(): Platform = LocalPlatform.current ?: rememberDefaultPlatform()

@Composable
internal expect fun rememberDefaultPlatform(): Platform

/** The detector networks the app carries and the player's pick between them. */
interface DetectorSource {
    /** Names of every detector shipped; a release build has one, so nothing is offered there. */
    fun available(): List<String>

    fun label(name: String): String

    /** The detector to use: the player's pick if it is still shipped, else the standard one. */
    fun chosen(): String

    fun choose(name: String)

    /** The loaded network, or null when it is missing or cannot be loaded. */
    fun load(name: String): com.opendarts.vision.ml.DartNet?

    /** What the network runs on, for the test log. */
    fun backendOf(net: com.opendarts.vision.ml.DartNet): String
}

/** A detector source with nothing in it, for platforms without a camera yet. */
object NoDetectors : DetectorSource {
    override fun available() = emptyList<String>()
    override fun label(name: String) = name
    override fun chosen() = ""
    override fun choose(name: String) {}
    override fun load(name: String): com.opendarts.vision.ml.DartNet? = null
    override fun backendOf(net: com.opendarts.vision.ml.DartNet) = "?"
}
