package com.opendarts.vision.ml

import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import com.opendarts.testing.assertEquals
import kotlin.test.Test

class WarpMapTest {
    private fun frame(): ColorFrame {
        val w = 200
        val h = 150
        val rgb = ByteArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) for (c in 0 until 3) rgb[(y * w + x) * 3 + c] = (x / 2 + y * 3 / 5 + c * 30).toByte()
        return ColorFrame(w, h, rgb)
    }

    // A skewed quad that reaches past the frame, so the slow edge path is used too.
    private val outToFrame = Homography.fromFourPoints(
        listOf(Point(0.0, 0.0), Point(64.0, 0.0), Point(64.0, 64.0), Point(0.0, 64.0)),
        listOf(Point(-20.0, 10.0), Point(190.0, 30.0), Point(210.0, 140.0), Point(10.0, 120.0)),
    )

    @Test
    fun theMapGivesTheSamePictureWithinTwoLevels() {
        val f = frame()
        val a = f.warp(outToFrame, 64).rgb
        val b = f.warp(WarpMap(outToFrame, 64, f.width, f.height)).rgb
        var worst = 0
        for (i in a.indices) worst = maxOf(worst, kotlin.math.abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)))
        assertEquals(true, worst <= 2)
    }

    @Test
    fun videoMapRebuildsInPlaceIncludingReflectionsAndPartialSpans() {
        val f = frame()
        val src = listOf(Point(0.0,0.0), Point(67.0,0.0), Point(67.0,67.0), Point(0.0,67.0))
        val map = WarpMap(outToFrame, 67, f.width, f.height, fast = true)
        val indices = map.index
        for (transform in listOf(outToFrame, Homography.fromFourPoints(src,
            listOf(Point(180.0,5.0), Point(-15.0,35.0), Point(-5.0,155.0), Point(220.0,110.0))))) {
            map.rebuild(transform)
            assertEquals(true, indices === map.index)
            val actual = f.warp(map).rgb
            val reference = f.warp(WarpMap(transform, 67, f.width, f.height)).rgb
            assertEquals(true, actual.indices.all { i ->
                kotlin.math.abs((actual[i].toInt() and 255) - (reference[i].toInt() and 255)) <= 2
            })
        }
    }

    @Test
    fun theOutputBufferIsReused() {
        val f = frame()
        val map = WarpMap(outToFrame, 64, f.width, f.height)
        val buffer = ByteArray(64 * 64 * 3)
        assertEquals(true, f.warp(map, buffer).rgb === buffer)
    }
}
