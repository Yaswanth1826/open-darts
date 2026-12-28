package com.opendarts.ui.camera

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Full-board, before/after model. All buffers belong to the video scoring worker. */
internal class VideoShaftNet(private val context: Context) : AutoCloseable {
    private var interpreter: Interpreter? = null
    private val input by lazy { ByteBuffer.allocateDirect(640*640*2*4).order(ByteOrder.nativeOrder()) }
    private val result = FloatArray(160*160*6)
    private val output by lazy { ByteBuffer.allocateDirect(result.size*4).order(ByteOrder.nativeOrder()) }
    private val values by lazy { FloatArray(640*640*2) }
    private val levels = FloatArray(256) { it / 255f }

    fun estimate(before: ByteArray, after: ByteArray): ShaftContact.Estimate? {
        val net = interpreter ?: run {
            val bytes = context.assets.open("shaft_auto4.tflite").use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            model.put(bytes)
            model.rewind()
            Interpreter(model, Interpreter.Options().setNumThreads(2)).also { interpreter = it }
        }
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

    override fun close() { interpreter?.close() }
}
