package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import com.opendarts.ui.camera.CameraFrame
import platform.UIKit.UIView

/*
 * The seam between the shared code and Swift. The Swift side (iosApp/OpenDarts/Bridges) implements these interfaces and
 * registers them in IosBridges at start-up, before the first screen; everything that carries bytes uses NSData, because
 * a Kotlin ByteArray is far too slow to fill from Swift. See HANDOFF.md ("iOS milestone 2").
 * A bridge that is not registered leaves its feature off: no camera, no spoken calls.
 */

/** The bridges Swift has registered. */
object IosBridges {
    var camera: IosCameraBridge? = null
    var detector: IosDetectorBridge? = null
    var speech: IosSpeechBridge? = null
}

/** Opens camera sessions (AVFoundation). The permission itself is asked from Kotlin. */
interface IosCameraBridge {
    fun makeSession(): IosCameraSession
}

/** One running camera: its preview and the frames it delivers. */
interface IosCameraSession {
    /** The live picture, letter-boxed so view coordinates map linearly to frame coordinates. */
    fun previewView(): UIView

    fun minZoom(): Double

    fun maxZoom(): Double

    fun setZoom(ratio: Double)

    /** Starts the camera; [sink] is called on a background thread, once per frame, with upright frames about 960 pixels wide. */
    fun start(sink: IosFrameSink)

    fun stop()
}

interface IosFrameSink {
    /** The frame is only valid during this call. */
    fun onFrame(frame: IosCameraFrame)
}

interface IosCameraFrame {
    fun width(): Int

    fun height(): Int

    /** width * height luminance bytes. */
    fun gray(): platform.Foundation.NSData

    /** width * height * 3 bytes, red green blue. */
    fun rgb(): platform.Foundation.NSData
}

/** Finds the Core ML dart detector in the app. */
interface IosDetectorBridge {
    fun isAvailable(): Boolean

    /** The loaded model, or null when it cannot be loaded. */
    fun load(): IosDetectorModel?
}

interface IosDetectorModel {
    /** The side of the square RGB picture it takes. */
    fun inputSize(): Int

    /** The output is [outputRows] x [outputCols] floats, rows being the box and class attributes (4 + classes). */
    fun outputRows(): Int

    fun outputCols(): Int

    /** [rgb] is inputSize x inputSize x 3 bytes; the answer is outputRows x outputCols 32-bit floats, or null if the model failed. */
    fun run(rgb: platform.Foundation.NSData): platform.Foundation.NSData?

    /** What it runs on, for the test log. */
    fun backend(): String

    fun close()
}

/** Spoken calls and short sounds (AVSpeechSynthesizer, AVAudioPlayer). */
interface IosSpeechBridge {
    /** [speed] is a multiple of the normal speaking rate; [queue] says it after what is being said instead of cutting it off. */
    fun speak(text: String, speed: Float, queue: Boolean)

    fun stop()

    /** Plays 16-bit mono little-endian samples. */
    fun play(pcm: platform.Foundation.NSData, sampleRate: Int)
}

/** The camera frame as the camera pipeline wants it; the grey and colour pictures are only copied out when asked for. */
internal fun IosCameraFrame.toCameraFrame(): CameraFrame {
    val w = width()
    val h = height()
    return CameraFrame({ com.opendarts.vision.GrayFrame(w, h, gray().toByteArray()) }) { com.opendarts.vision.ml.ColorFrame(w, h, rgb().toByteArray()) }
}
