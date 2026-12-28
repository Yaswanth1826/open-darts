package com.opendarts.vision.ml

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.TrackerEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfirmationPassTest {
    private val modes = listOf(MlTrackerConfig.EXPERIMENTAL, MlTrackerConfig.ACCURACY_FIRST)
    private val frame = ColorFrame(128, 128, ByteArray(128 * 128 * 3))
    private val scale = TwoPassDetector.FLAT_SCALE
    private fun corners(s: Double) = BoardGeometry.MODEL_CALIBRATION_POINTS.mapIndexed { i, p ->
        Detection(i + 1, 0.96f, 0.5 + p.x * s, 0.5 - p.y * s)
    }

    private class Script(private val answer: (Int) -> List<Detection>) : DartNet {
        override val inputSize = 128
        var calls = 0
        override fun run(image: ColorFrame) = answer(++calls)
    }

    private fun project(x: Double, y: Double, tilt: Double): Point {
        val depth = 1.0 + tilt * x / BoardGeometry.DOUBLE_OUTER_RADIUS
        return Point(64 + x * 0.25 / depth, 64 - y * 0.25 / depth)
    }

    private fun board(tilt: Double) = BoardGeometry.MODEL_CALIBRATION_POINTS.map { project(it.x, it.y, tilt) }

    @Test
    fun autoReflectsOnlyOppositeViewsAndKeepsBoardNetWireOrder() {
        val net = Script { listOf(Detection(0, 0.97f, 0.5 + 80 * scale, 0.5 - 30 * scale)) }
        val detector = TwoPassDetector(net, zoomPass = false, farPass = false)
        fun check(tilt: Double, mirror: Boolean) {
            val fit = board(tilt)
            val result = detector.detect(frame, autoBoard = fit)
            assertTrue(result.fresh)
            assertEquals(fit, result.calibration)
            assertEquals(mirror, detector.reflected)
            val expected = project(if (mirror) -80.0 else 80.0, 30.0, tilt)
            assertEquals(expected.x, result.darts.single().x, 1e-6)
            assertEquals(expected.y, result.darts.single().y, 1e-6)
            assertEquals(1, detector.spent.runs)
        }
        check(0.0, false)
        check(0.18, true)
        check(-0.18, false)
        check(0.18, true)
        detector.reset()
        assertFalse(detector.reflected)
    }

    @Test
    fun moderateOppositeViewReflectsWithoutFlappingOrReusingThePreviousSide() {
        val net = Script { listOf(Detection(0, 0.9f, 0.5 + 65 * scale, 0.5)) }
        val detector = TwoPassDetector(net, zoomPass = false, farPass = false)
        fun check(ratio: Double, mirror: Boolean) {
            val tilt = (ratio - 1) / (ratio + 1)
            val found = detector.detect(frame, autoBoard = board(tilt))
            assertEquals(mirror, detector.reflected)
            assertEquals(mirror, found.darts.single().x < 64)
        }
        check(1.03, false)
        check(1.07, true)
        check(1.14, true)
        check(1.03, true)
        check(1.01, false)
        check(0.91, false)
    }

    @Test
    fun autoRetriesSmallUnnoticedImpactsAndDefersOnlyAnIsolatedZoom() {
        val tip = Detection(0, 0.97f, 0.5, 0.5)
        val net = Script { if (it == 3) emptyList() else listOf(tip) }
        val detector = TwoPassDetector(net, farPass = false)
        fun look() = detector.detect(frame, autoBoard = board(0.18))
        assertEquals(1, look().darts.size)
        assertEquals(1, net.calls)
        repeat(2) { assertFalse(look().fresh) }
        assertTrue(look().fresh)
        assertEquals(1, detector.spent.zoomRuns)
        val pair = Script { listOf(tip, Detection(0, 0.2f, 0.5 + 9 * scale, 0.5)) }
        val close = TwoPassDetector(pair, farPass = false)
        close.detect(frame, autoBoard = board(0.18))
        assertEquals(1, close.spent.zoomRuns)
    }

    private fun play(config: MlTrackerConfig, detector: TwoPassDetector): Int {
        lateinit var tracker: MlDartTracker
        tracker = MlDartTracker({ image, hint ->
            detector.detect(image, hint, forceFresh = tracker.wantsFreshLook)
        }, config)
        val events = (1..9).flatMap { tracker.process(frame, it * 500L) }
        assertFalse(tracker.hasPendingDart)
        return events.filterIsInstance<TrackerEvent.DartLanded>().size
    }

    @Test
    fun onlyARepeatedlyVisibleSecondTipScores() {
        val anchor = Detection(0, 0.97f, 0.5, 0.3)
        val extra = Detection(0, 0.96f, 0.5 + 20 * scale, 0.5)
        for (config in modes) for (persistent in listOf(false, true)) {
            val net = Script { call ->
                when {
                    call == 1 -> corners(1.0 / 640)
                    call % 2 == 0 -> corners(scale) + anchor
                    call == 3 || persistent -> listOf(extra)
                    else -> emptyList()
                }
            }
            val detector = TwoPassDetector(net, farPass = false)
            assertEquals(if (persistent) 2 else 1, play(config, detector))
            assertTrue(detector.spent.zoomRuns >= 2)
            assertTrue(detector.spent.skipped > 0)
        }
    }

    @Test
    fun onlyARepeatedlyVisibleFarMissScores() {
        val far = Detection(0, 0.96f, 0.5 + 260.0 / 640, 0.5)
        for (config in modes) for (persistent in listOf(false, true)) {
            val net = Script { call ->
                when {
                    call == 1 -> corners(1.0 / 640) + far
                    call == 2 || call % 2 == 1 -> corners(scale)
                    persistent -> listOf(far)
                    else -> emptyList()
                }
            }
            val detector = TwoPassDetector(net, zoomPass = false)
            assertEquals(if (persistent) 1 else 0, play(config, detector))
            assertTrue(detector.spent.farRuns >= 1)
            assertTrue(detector.spent.skipped > 0)
        }
    }

    @Test
    fun anEmptyZoomIsRetriedWhenAnotherDartLandsByTheSameAnchor() {
        val anchor = Detection(0, 0.97f, 0.5, 0.5)
        val net = Script { call ->
            when (call) {
                2 -> emptyList()
                5 -> listOf(Detection(0, 0.96f, 0.5 + 20 * scale, 0.5))
                else -> corners(scale) + anchor
            }
        }
        fun patch(at: Int) = ColorFrame(128, 128, frame.rgb.copyOf().also { rgb ->
            for (y in at until at + 8) rgb.fill(100, 3 * (128 * y + at), 3 * (128 * y + at + 8))
        })
        val hint = corners(scale).map { Point(it.x * 128, it.y * 128) }
        val detector = TwoPassDetector(net, farPass = false)
        assertEquals(1, detector.detect(frame, hint).darts.size)
        assertEquals(1, detector.detect(patch(4), hint).darts.size)
        assertEquals(1, detector.spent.zoomRuns)
        assertEquals(2, detector.detect(patch(64), hint).darts.size)
        assertEquals(2, detector.spent.zoomRuns)
    }

    @Test
    fun aQueuedZoomDoesNotBecomeFreshWhenBoardNetSuppliesCorners() {
        val first = Detection(0, 0.97f, 0.5, 0.3)
        val other = Detection(0, 0.95f, 0.5, 0.7)
        val net = Script { call ->
            when (call) {
                1 -> corners(scale) + first
                2 -> listOf(Detection(0, 0.96f, 0.5 + 20 * scale, 0.5))
                3 -> corners(scale) + first + other
                else -> emptyList()
            }
        }
        val hint = corners(scale).map { Point(it.x * 128, it.y * 128) }
        val detector = TwoPassDetector(net, farPass = false)
        val original = detector.detect(frame, hint)
        val next = detector.detect(frame, hint, forceFresh = true).withCorners(hint)
        assertEquals(2, next.darts.size)
        assertEquals(listOf(original.darts.last()), next.heldDarts)
        assertEquals(2, detector.spent.zoomRuns)
    }
}
