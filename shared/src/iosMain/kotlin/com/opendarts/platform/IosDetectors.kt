package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import com.opendarts.vision.ml.ColorFrame
import com.opendarts.vision.ml.DartNet
import com.opendarts.vision.ml.Detection
import com.opendarts.vision.ml.YoloDecoder

/** The trained dart detector run by the Swift Core ML bridge; the output is read exactly as the Android TensorFlow Lite one is. */
class IosDartNet(private val model: IosDetectorModel) : DartNet {
    override val inputSize: Int = model.inputSize()
    private val rows = model.outputRows()
    private val cols = model.outputCols()

    val backend: String get() = model.backend()

    override fun run(image: ColorFrame): List<Detection> {
        require(image.width == inputSize && image.height == inputSize)
        val answer = model.run(image.rgb.toNSData()) ?: return emptyList()
        val output = answer.toFloatArray()
        if (output.size < rows * cols) return emptyList()
        return YoloDecoder.decode(output, rows, cols, inputSize, scoreThreshold = YoloDecoder.WEAK_SCORE, suppressDistance = YoloDecoder.TIP_SEPARATION)
    }
}

/** The one detector shipped in the iOS app (`DartNet.mlpackage`); none is offered while the model or its bridge is missing. */
class IosDetectors(private val prefs: KeyValueStore) : DetectorSource {
    private val name = "DartNet"

    override fun available(): List<String> = if (IosBridges.detector?.isAvailable() == true) listOf(name) else emptyList()

    override fun label(name: String) = "Standard"

    override fun chosen(): String = name

    override fun choose(name: String) {
        prefs.putString("detector", name)
    }

    override fun load(name: String): DartNet? =
        runCatching { IosBridges.detector?.load()?.let { IosDartNet(it) } }.getOrNull()

    override fun backendOf(net: DartNet) = (net as? IosDartNet)?.backend ?: "?"
}
