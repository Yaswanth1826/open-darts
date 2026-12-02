package com.opendarts.vision.ml

import com.opendarts.testing.assertEquals
import kotlin.test.Test

class FrameChangeTest {
    private fun frame(level: Int = 120, dart: Boolean = false, shift: Int = 0): ColorFrame {
        val w = 640
        val h = 480
        val rgb = ByteArray(w * h * 3) { (level + shift).toByte() }
        if (dart) for (y in 200 until 260) for (x in 300 until 312) for (c in 0 until 3) rgb[(y * w + x) * 3 + c] = 10
        return ColorFrame(w, h, rgb)
    }

    @Test
    fun theFirstFrameCountsAsChanged() = assertEquals(true, FrameChange().changed(frame()))

    @Test
    fun anIdenticalFrameIsNotChanged() {
        val c = FrameChange()
        c.changed(frame())
        assertEquals(false, c.changed(frame()))
    }

    @Test
    fun aWholePictureBrightnessChangeIsNotChanged() {
        val c = FrameChange()
        c.changed(frame())
        assertEquals(false, c.changed(frame(shift = 12)))
    }

    @Test
    fun aNewDartIsAChange() {
        val c = FrameChange()
        c.changed(frame())
        assertEquals(true, c.changed(frame(dart = true)))
    }
}
