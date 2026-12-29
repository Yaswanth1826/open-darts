package com.opendarts.vision.ml

import com.opendarts.geometry.Homography
import kotlin.math.floor
/** 8-bit RGB image, row-major, three bytes per pixel. */
class ColorFrame(val width: Int, val height: Int, val rgb: ByteArray) {
    init { require(rgb.size == width * height * 3) { "pixel buffer does not match ${width}x$height" } }

    /**
     * Resamples a square window of this frame, centred on ([centreX], [centreY]) with the given [side] in pixels,
     * to an [outSize] x [outSize] image. Parts of the window outside the frame are filled with grey.
     * Pixel centres are at +0.5, so a window covering the whole frame keeps its geometry exactly.
     */
    fun window(centreX: Double, centreY: Double, side: Double, outSize: Int): ColorFrame {
        val out = ByteArray(outSize * outSize * 3)
        val scale = side / outSize
        val x0 = centreX - side / 2
        val y0 = centreY - side / 2
        for (oy in 0 until outSize) {
            val sy = y0 + (oy + 0.5) * scale - 0.5
            for (ox in 0 until outSize) {
                val sx = x0 + (ox + 0.5) * scale - 0.5
                sample(sx, sy, out, (oy * outSize + ox) * 3)
            }
        }
        return ColorFrame(outSize, outSize, out)
    }

    /**
     * Resamples this frame through [outToFrame], which maps pixel coordinates of the [outSize] x [outSize] output
     * to pixel coordinates of this frame (both with the usual top-left origin), so a skewed view of a flat object
     * can be flattened. Samples outside the frame are filled with grey.
     */
    fun warp(outToFrame: Homography, outSize: Int): ColorFrame {
        val out = ByteArray(outSize * outSize * 3)
        val m = outToFrame.matrix
        var o = 0
        for (oy in 0 until outSize) {
            val y = oy + 0.5
            val rowX = m[1] * y + m[2]
            val rowY = m[4] * y + m[5]
            val rowW = m[7] * y + m[8]
            for (ox in 0 until outSize) {
                val x = ox + 0.5
                val w = m[6] * x + rowW
                sample((m[0] * x + rowX) / w - 0.5, (m[3] * x + rowY) / w - 0.5, out, o)
                o += 3
            }
        }
        return ColorFrame(outSize, outSize, out)
    }

    /**
     * Same result as [warp] (to within 1/256 of a grey level) but through a [WarpMap], so a board that has not moved is flattened by
     * reading pixels only, and the result goes into [into] when it is given (and fits), so nothing is allocated per look.
     */
    fun warp(map: WarpMap, into: ByteArray? = null): ColorFrame {
        require(map.srcWidth == width && map.srcHeight == height) { "warp map was made for another frame size" }
        val size = map.outSize
        val out = into?.takeIf { it.size == size * size * 3 } ?: ByteArray(size * size * 3)
        val m = map.matrix
        val index = map.index
        val wx = map.wx
        val wy = map.wy
        val src = rgb
        val stride = width * 3
        var o = 0
        for (i in 0 until size * size) {
            val p = index[i]
            if (p >= 0) {
                val a = wx[i].toInt() and 0xFF
                val b = wy[i].toInt() and 0xFF
                val na = 256 - a
                val nb = 256 - b
                for (c in 0 until 3) {
                    val q = p + c
                    val top = (src[q].toInt() and 0xFF) * na + (src[q + 3].toInt() and 0xFF) * a
                    val bottom = (src[q + stride].toInt() and 0xFF) * na + (src[q + stride + 3].toInt() and 0xFF) * a
                    out[o + c] = ((top * nb + bottom * b + 32768) shr 16).toByte()
                }
            } else {
                val oy = i / size
                val ox = i - oy * size
                val x = ox + 0.5
                val y = oy + 0.5
                val w = m[6] * x + m[7] * y + m[8]
                sample((m[0] * x + m[1] * y + m[2]) / w - 0.5, (m[3] * x + m[4] * y + m[5]) / w - 0.5, out, o)
            }
            o += 3
        }
        return ColorFrame(size, size, out)
    }

    private fun sample(sx: Double, sy: Double, out: ByteArray, o: Int) {
        if (!(sx >= -1 && sy >= -1 && sx <= width && sy <= height)) {
            out[o] = PAD; out[o + 1] = PAD; out[o + 2] = PAD
            return
        }
        val ix = floor(sx).toInt()
        val iy = floor(sy).toInt()
        val fx = sx - ix
        val fy = sy - iy
        if (ix >= 0 && iy >= 0 && ix + 1 < width && iy + 1 < height) {
            val p00 = (iy * width + ix) * 3
            val p01 = p00 + width * 3
            for (c in 0 until 3) {
                val v00 = rgb[p00 + c].toInt() and 0xFF; val v10 = rgb[p00 + 3 + c].toInt() and 0xFF
                val v01 = rgb[p01 + c].toInt() and 0xFF; val v11 = rgb[p01 + 3 + c].toInt() and 0xFF
                val v = (v00 * (1 - fx) + v10 * fx) * (1 - fy) + (v01 * (1 - fx) + v11 * fx) * fy
                out[o + c] = (v + 0.5).toInt().toByte()
            }
            return
        }
        for (c in 0 until 3) {
            val v00 = at(ix, iy, c); val v10 = at(ix + 1, iy, c)
            val v01 = at(ix, iy + 1, c); val v11 = at(ix + 1, iy + 1, c)
            val v = (v00 * (1 - fx) + v10 * fx) * (1 - fy) + (v01 * (1 - fx) + v11 * fx) * fy
            out[o + c] = (v + 0.5).toInt().coerceIn(0, 255).toByte()
        }
    }
    private fun at(x: Int, y: Int, c: Int): Int {
        val cx = x.coerceIn(0, width - 1)
        val cy = y.coerceIn(0, height - 1)
        return rgb[(cy * width + cx) * 3 + c].toInt() and 0xFF
    }

    private companion object {
        const val PAD: Byte = 114
    }
}

/**
 * Where every pixel of a flattened [outSize] image comes from in a [srcWidth] x [srcHeight] frame, worked out once for one homography:
 * the byte offset of its top-left source pixel and the blend weights in 1/256. A pixel that does not lie fully inside the frame has
 * index -1 and is sampled the slow way, so the edges behave exactly as in [ColorFrame.warp].
 */
class WarpMap(outToFrame: Homography, val outSize: Int, val srcWidth: Int, val srcHeight: Int,
              private val fast: Boolean = false) {
    val matrix: DoubleArray = outToFrame.matrix.copyOf()
    val index = IntArray(outSize * outSize)
    val wx = ByteArray(outSize * outSize)
    val wy = ByteArray(outSize * outSize)

    private val nodes = outSize / NODE_STEP + 2
    private val nodeX = DoubleArray(nodes * nodes)
    private val nodeY = DoubleArray(nodes * nodes)

    init { project() }

    /** The video detector exclusively owns this table. Keep its buffers through camera motion. */
    internal fun rebuild(transform: Homography) {
        transform.matrix.copyInto(matrix)
        project()
    }

    private fun project() {
        val m = matrix
        var smooth = true
        var sign = 0.0
        for (ny in 0 until nodes) for (nx in 0 until nodes) {
            val x = nx * NODE_STEP + 0.5
            val y = ny * NODE_STEP + 0.5
            val w = m[6] * x + m[7] * y + m[8]
            if (!w.isFinite() || w == 0.0 || (sign != 0.0 && (w > 0) != (sign > 0))) smooth = false
            sign = w
            nodeX[ny * nodes + nx] = (m[0] * x + m[1] * y + m[2]) / w - 0.5
            nodeY[ny * nodes + nx] = (m[3] * x + m[4] * y + m[5]) / w - 0.5
        }
        if (fast && smooth && nodeX.all { it in -16000.0..16000.0 } && nodeY.all { it in -16000.0..16000.0 }) {
            scanLines()
            return
        }
        var i = 0
        for (oy in 0 until outSize) {
            val y = oy + 0.5
            val ny = oy / NODE_STEP
            val fy = (oy - ny * NODE_STEP).toDouble() / NODE_STEP
            for (ox in 0 until outSize) {
                val sx: Double
                val sy: Double
                if (smooth) {
                    // The flattening is a smooth map, so between nodes 8 pixels apart a straight blend is exact to a few thousandths of a pixel.
                    val nx = ox / NODE_STEP
                    val fx = (ox - nx * NODE_STEP).toDouble() / NODE_STEP
                    val a = ny * nodes + nx
                    val b = a + nodes
                    sx = (nodeX[a] * (1 - fx) + nodeX[a + 1] * fx) * (1 - fy) + (nodeX[b] * (1 - fx) + nodeX[b + 1] * fx) * fy
                    sy = (nodeY[a] * (1 - fx) + nodeY[a + 1] * fx) * (1 - fy) + (nodeY[b] * (1 - fx) + nodeY[b + 1] * fx) * fy
                } else {
                    val x = ox + 0.5
                    val w = m[6] * x + m[7] * y + m[8]
                    sx = (m[0] * x + m[1] * y + m[2]) / w - 0.5
                    sy = (m[3] * x + m[4] * y + m[5]) / w - 0.5
                }
                val ix = floor(sx).toInt()
                val iy = floor(sy).toInt()
                if (sx.isFinite() && sy.isFinite() && ix >= 0 && iy >= 0 && ix + 1 < srcWidth && iy + 1 < srcHeight) {
                    index[i] = (iy * srcWidth + ix) * 3
                    wx[i] = ((sx - ix) * 256).toInt().coerceIn(0, 255).toByte()
                    wy[i] = ((sy - iy) * 256).toInt().coerceIn(0, 255).toByte()
                } else index[i] = -1
                i++
            }
        }
    }

    /** Interpolate the same eight-pixel cells using 16 fractional bits. Each
     * span restarts at its true endpoint, so rounding cannot accumulate across the row. */
    private fun scanLines() {
        var i = 0
        for (y in 0 until outSize) {
            val row = (y / NODE_STEP) * nodes
            val v = (y % NODE_STEP).toDouble() / NODE_STEP
            var leftX = nodeX[row]*(1-v) + nodeX[row+nodes]*v
            var leftY = nodeY[row]*(1-v) + nodeY[row+nodes]*v
            for (x in 0 until outSize step NODE_STEP) {
                val k = row + x / NODE_STEP + 1
                val rightX = nodeX[k]*(1-v) + nodeX[k+nodes]*v
                val rightY = nodeY[k]*(1-v) + nodeY[k+nodes]*v
                var u = (leftX * 65536).toInt()
                var w = (leftY * 65536).toInt()
                val du = ((rightX-leftX) * (65536/NODE_STEP)).toInt()
                val dw = ((rightY-leftY) * (65536/NODE_STEP)).toInt()
                for (j in 0 until minOf(NODE_STEP, outSize-x)) {
                    val ix = u shr 16
                    val iy = w shr 16
                    index[i] = if (ix >= 0 && iy >= 0 && ix+1 < srcWidth && iy+1 < srcHeight)
                        (iy * srcWidth + ix) * 3 else -1
                    wx[i] = (u shr 8).toByte()
                    wy[i] = (w shr 8).toByte()
                    u += du
                    w += dw
                    i++
                }
                leftX = rightX
                leftY = rightY
            }
        }
    }

    private companion object {
        const val NODE_STEP = 8
    }
}
