package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Homography
import com.opendarts.geometry.Point
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoardCalibratorTest {
    private val width = 640
    private val height = 480
    private val frame = ColorFrame(width, height, ByteArray(width * height * 3))

    /** A network that sees a board whose four calibration corners are at [corners] (frame pixels), and a hand over [handShare] of the cells. */
    private class FakeNet(val width: Int, val height: Int, var corners: List<Point>, var handShare: Double = 0.0, var visible: Boolean = true, override val inputSize: Int = 256) : BoardNet {
        override fun run(input: FloatArray): FloatArray {
            val mmToFrame = Homography.fromFourPoints(BoardCalibrator.REFERENCE_MM.drop(1), corners)
            val toMm = mmToFrame.inverse()
            val side = maxOf(width, height).toDouble()
            val g = inputSize / 4
            val out = FloatArray(g * g * 3)
            val rng = kotlin.random.Random(3)
            for (cy in 0 until g) for (cx in 0 until g) {
                val fx = (cx + 0.5) * 4 * side / inputSize + width / 2.0 - side / 2
                val fy = (cy + 0.5) * 4 * side / inputSize + height / 2.0 - side / 2
                val mm = toMm.apply(fx, fy)
                val i = (cy * g + cx) * 3
                val noise = { (rng.nextDouble() - 0.5) * 3 } // 3 mm of jitter
                val hand = rng.nextDouble() < handShare
                out[i] = ((mm.x + noise()) / 100 + if (hand) 0.6 else 0.0).toFloat()
                out[i + 1] = ((mm.y + noise()) / 100 + if (hand) -0.4 else 0.0).toFloat()
                out[i + 2] = if (visible && hypot(mm.x, mm.y) <= 200) 1f else -1f
            }
            return out
        }
    }

    private val truth = listOf(Point(150.0, 90.0), Point(500.0, 110.0), Point(530.0, 400.0), Point(120.0, 380.0))

    private fun assertCorners(expected: List<Point>, got: List<Point>?, tolerance: Double) {
        assertNotNull(got)
        for (i in 0 until 4) assertTrue(hypot(expected[i].x - got[i].x, expected[i].y - got[i].y) < tolerance, "corner $i: ${got[i]} vs ${expected[i]}")
    }

    @Test
    fun findsTheCornersFromTheMaps() {
        val look = BoardCalibrator(FakeNet(width, height, truth)).update(frame)
        assertEquals(BoardLook.State.INIT, look.state)
        assertCorners(truth, look.corners, 3.0)
    }

    @Test
    fun keepsTheBoardWhenAHandCoversMostOfIt() {
        val net = FakeNet(width, height, truth)
        val cal = BoardCalibrator(net)
        cal.update(frame)
        net.handShare = 0.7
        val look = cal.update(frame)
        assertEquals(BoardLook.State.HELD, look.state)
        assertCorners(truth, look.corners, 3.0)
    }

    @Test
    fun liveFollowsEveryVisiblePoseAndFlagsAnOcclusion() {
        val net = FakeNet(width, height, truth)
        val cal = BoardCalibrator.live(net)
        cal.update(frame)
        for (shift in listOf(42, -50, 23, -35)) {
            net.corners = truth.map { Point(it.x + shift, it.y - shift / 2) }
            val look = cal.update(frame)
            assertEquals(BoardLook.State.MOVED, look.state)
            assertCorners(net.corners, look.corners, 3.0)
        }
        net.visible = false
        assertEquals(BoardLook.State.HELD, cal.update(frame).state)
    }

    @Test
    fun fastLiveChecksEdgesEveryTimeAndRefreshesAfterFiveSkips() {
        val net = FakeNet(width, height, truth)
        val cal = BoardCalibrator.fastLive(net)
        val image = ColorFrame(width, height, kotlin.random.Random(11).nextBytes(width * height * 3))
        repeat(2) { cal.update(image) }
        repeat(5) { assertEquals(BoardLook.State.REUSED, cal.update(image).state) }
        assertEquals(BoardLook.State.TRACKING, cal.update(image).state)
        assertEquals(BoardLook.State.REUSED, cal.update(image).state)
        net.visible = false
        assertEquals(BoardLook.State.HELD, cal.update(frame).state)
        assertEquals(BoardLook.State.HELD, cal.update(image).state)
    }

    @Test
    fun liveReusesOnlyVerifiedStationaryBoardsAndRefreshesAfterTwoSkips() {
        val net = FakeNet(width, height, truth)
        val cal = BoardCalibrator.live(net)
        val rng = kotlin.random.Random(11)
        val image = ColorFrame(width, height, rng.nextBytes(width * height * 3))
        val landed = ColorFrame(width, height, image.rgb.copyOf().also {
            for (y in 200 until 260) it.fill(0, 3 * (y * width + 305), 3 * (y * width + 330))
        })
        assertEquals(BoardLook.State.INIT, cal.update(image).state)
        assertEquals(BoardLook.State.TRACKING, cal.update(image).state)
        repeat(2) { assertEquals(BoardLook.State.REUSED, cal.update(landed).state) }
        assertEquals(BoardLook.State.TRACKING, cal.update(landed).state)
        net.corners = truth.map { Point(it.x + 40, it.y) }
        val shifted = ColorFrame(width, height, ByteArray(image.rgb.size).also {
            image.rgb.copyInto(it, 120, 0, image.rgb.size - 120)
        })
        assertEquals(BoardLook.State.MOVED, cal.update(shifted).state)
        assertEquals(BoardLook.State.TRACKING, cal.update(shifted).state)
        cal.reset()
        assertEquals(BoardLook.State.INIT, cal.update(shifted).state)
        assertEquals(BoardLook.State.TRACKING, cal.update(shifted).state)
        net.visible = false
        assertEquals(BoardLook.State.HELD, cal.update(frame).state)
        assertEquals(BoardLook.State.HELD, cal.update(shifted).state)
    }

    @Test
    fun followsACameraMoveOnlyAfterSeveralAgreeingLooks() {
        val net = FakeNet(width, height, truth)
        val cal = BoardCalibrator(net)
        cal.update(frame)
        val moved = truth.map { Point(it.x + 40, it.y + 25) }
        net.corners = moved
        for (i in 0 until 3) {
            assertEquals(BoardLook.State.HELD, cal.update(frame).state)
            assertCorners(truth, cal.last.corners, 3.0)
        }
        val look = cal.update(frame)
        assertEquals(BoardLook.State.MOVED, look.state)
        assertCorners(moved, look.corners, 3.0)
    }

    @Test
    fun noBoardGivesNoCorners() {
        val net = FakeNet(width, height, truth, visible = false)
        assertNull(BoardCalibrator(net).update(frame).corners)
    }
}
