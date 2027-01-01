package com.opendarts.ui.camera

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Full-board, before/after model. All buffers belong to the video scoring worker. */
internal class VideoShaftNet(private val context: Context) : AutoCloseable {
    companion object {
        const val FULL = "shaft_auto4.tflite"
        const val CROP = "shaft_auto3.tflite"
    }

    private var interpreter: Interpreter? = null
    private var local: Interpreter? = null
    private val localInput by lazy { ByteBuffer.allocateDirect(160*160*2*4).order(ByteOrder.nativeOrder()) }
    private val localResult by lazy { FloatArray(40*40*6) }
    private val localOutput by lazy { ByteBuffer.allocateDirect(localResult.size*4).order(ByteOrder.nativeOrder()) }
    private val input by lazy { ByteBuffer.allocateDirect(640*640*2*4).order(ByteOrder.nativeOrder()) }
    private val result = FloatArray(160*160*6)
    private val output by lazy { ByteBuffer.allocateDirect(result.size*4).order(ByteOrder.nativeOrder()) }
    private val values by lazy { FloatArray(640*640*2) }
    private val levels = FloatArray(256) { it / 255f }

    private fun load(name: String): Interpreter {
        val bytes = context.assets.open(name).use { it.readBytes() }
        val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        model.put(bytes)
        model.rewind()
        return Interpreter(model, Interpreter.Options().setNumThreads(2))
    }

    fun crop(region: ShaftContact.Crop): ShaftContact.Estimate? {
        val net = local ?: load(CROP).also { local = it }
        localInput.rewind()
        localInput.asFloatBuffer().put(region.pair)
        localOutput.rewind()
        net.run(localInput, localOutput)
        localOutput.rewind()
        localOutput.asFloatBuffer().get(localResult)
        return ShaftContact.decode(region, localResult)
    }

    fun estimate(before: ByteArray, after: ByteArray): ShaftContact.Estimate? {
        val net = interpreter ?: load(FULL).also { interpreter = it }
        val pair = values
        for (i in before.indices) {
            pair[2*i] = levels[before[i].toInt() and 255]
            pair[2*i+1] = levels[after[i].toInt() and 255]
        }
        input.rewind()
        input.asFloatBuffer().put(pair)
        output.rewind()
        net.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(result)
        return ShaftContact.fullBoard(result)
    }

    override fun close() {
        local?.close()
        interpreter?.close()
    }
}
