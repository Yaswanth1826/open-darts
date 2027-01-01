package com.opendarts.ui.camera

import com.opendarts.geometry.BoardGeometry
import com.opendarts.geometry.Point
import com.opendarts.vision.ml.TwoPassDetector
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** When the dart is nearly end-on, a flight can look more like a point
 * than the actual contact. Only review an isolated, compact vertical change.
 * The quarter-turned shaft crop votes on the segment, never the position.
 * The tracker still requires the same correction on two fresh frames. */
internal object CompactContact {
    private const val scale = 640 * TwoPassDetector.FLAT_SCALE

    fun review(before: ByteArray, current: ByteArray, raw: Point, known: List<Point>,
               pair: FloatArray, rotated: FloatArray, local: (ShaftContact.Crop) -> ShaftContact.Estimate?,
               reversed: () -> List<Point>): Point? {
        fun isolated(p: Point) = known.none { hypot(p.x-it.x, p.y-it.y) <= 45 }
        fun singleBand(p: Point) = when (hypot(p.x, p.y)) {
            in 20.0..95.0 -> 1
            in 107.0..160.0 -> 2
            else -> 0
        }
        val band = singleBand(raw)
        if (band == 0 || !isolated(raw)) return null
        val x = (320 + raw.x * scale).roundToInt()
        val y = (320 - raw.y * scale).roundToInt()
        var above = 0
        var below = 0
        var total = 0
        var distant = 0
        for (dy in -68..68) for (dx in -68..68) {
            val r = dx*dx + dy*dy
            if (r !in 100..68*68 || !changed(before, current, x+dx, y+dy)) continue
            total++
            if (r > 56*56) distant++
            if (abs(dy) > abs(dx)) {
                if (dy < 0) above++ else below++
            }
        }
        if (total !in 80..800 || maxOf(above, below)*4 < total*3 || distant*10 > total) return null
        val crop = ShaftContact.videoCrop(before, current, raw, pair)
        // Rotate both channels together so a steep shaft becomes horizontal.
        for (j in 0 until 160) for (i in 0 until 160) {
            val src = 2*(j*160+i)
            val dst = 2*(i*160+159-j)
            rotated[dst] = pair[src]
            rotated[dst+1] = pair[src+1]
        }
        val shaft = local(crop.copy(pair = rotated)) ?: return null
        if (shaft.tip + shaft.shaft < 12 || shaft.shaft < 3 || shaft.axisLength < 10) return null
        val point = Point((crop.x - crop.y) / scale - shaft.board.y,
            (640 - 159 - crop.x - crop.y) / scale + shaft.board.x)
        val segment = BoardGeometry.hitInPicture(point)
        val order = BoardGeometry.SEGMENT_ORDER
        val gap = abs(order.indexOf(segment.base) - order.indexOf(BoardGeometry.hitInPicture(raw).base))
        if ((gap != 1 && gap != order.lastIndex) || singleBand(point) != band ||
            BoardGeometry.wireMarginMm(point) < 1 || !isolated(point)) return null
        val tip = reversed().singleOrNull { hypot(it.x-raw.x, it.y-raw.y) <= 40 } ?: return null
        if (singleBand(tip) != band || !isolated(tip) || BoardGeometry.hitInPicture(tip) != segment ||
            BoardGeometry.wireMarginMm(tip) < 2 || abs(tip.x-raw.x) > 8 ||
            (tip.y-raw.y)*(if (above > below) 1 else -1) !in 15.0..40.0) return null
        val u = (320 + tip.x * scale).roundToInt()
        val v = (320 - tip.y * scale).roundToInt()
        var pixels = 0
        for (j in v-7..v+7) for (i in u-7..u+7) if (changed(before, current, i, j)) pixels++
        return tip.takeIf { pixels >= 12 }
    }

    private fun changed(before: ByteArray, current: ByteArray, x: Int, y: Int): Boolean {
        val i = y*640 + x
        val v = current[i].toInt() and 255
        val diff = v - (before[i].toInt() and 255)
        if (abs(diff) < 36) return false
        for (dy in -1..1) for (dx in -1..1) {
            val d = v - (before[i+dy*640+dx].toInt() and 255)
            if (if (diff > 0) d < 36 else d > -36) return false
        }
        return true
    }
}
