package com.opendarts.ui.camera

import com.opendarts.geometry.Point
import com.opendarts.vision.ml.TwoPassDetector
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

class Auto3DiagnosticsTest {
    @Test fun mirroredPairKeepsBeforeAfterOrderAndCorrectBoardSide() {
        val before = ByteArray(640 * 640 * 3)
        val after = ByteArray(before.size)
        val i = ((320 - 40) * 640 + 639 - 400) * 3
        after.fill(-1, i, i + 3)
        val scale = TwoPassDetector.FLAT_SCALE * 640
        val crop = ShaftContact.crop(before, after, Point(80 / scale, 40 / scale), true)
        assertEquals(320, crop.x)
        assertEquals(200, crop.y)
        assertEquals(0f, crop.pair[2 * (80 * 160 + 80)], 0f)
        assertEquals(1f, crop.pair[2 * (80 * 160 + 80) + 1], 0f)
        val out = FloatArray(40 * 40 * 6)
        assertNull(ShaftContact.decode(crop, out))
        val tip = (20 * 40 + 20) * 6
        out[tip] = 3f
        val shaft = tip + 6 * 5 + 3
        out[shaft] = 3f
        out[shaft + 1] = -.5f
        val contact = requireNotNull(ShaftContact.decode(crop, out))
        assertEquals(81.5 / scale, contact.board.x, 1e-6)
        assertEquals(38.5 / scale, contact.board.y, 1e-6)
        assertEquals(.5, contact.tip, 1e-6)
        assertEquals(.225, contact.shaft, 1e-6)
    }

    @Test fun losslessPngPreservesRgbMetadataAndOutput() {
        val rgb = ByteArray(640 * 640 * 3) { (it * 17).toByte() }
        val raw = floatArrayOf(.83f, -.024f)
        val prior = ByteArray(640 * 640) { it.toByte() }
        val png = ProbePng.encode(rgb, "{}", raw, prior)
        val buffer = ByteBuffer.wrap(png)
        buffer.position(8)
        val chunks = mutableMapOf<String, ByteArray>()
        while (buffer.hasRemaining()) {
            val n = buffer.int
            val name = ByteArray(4).also { buffer.get(it) }
            val data = ByteArray(n).also { buffer.get(it) }
            assertEquals(CRC32().apply { update(name); update(data) }.value.toInt(), buffer.int)
            chunks[String(name)] = data
        }
        val decoded = InflaterInputStream(ByteArrayInputStream(chunks.getValue("IDAT"))).use { it.readBytes() }
        val restored = ByteArray(rgb.size)
        assertEquals(1921 * 640, decoded.size)
        for (row in 0 until 640) {
            assertEquals(0, decoded[row * 1921].toInt())
            decoded.copyInto(restored, 1920 * row, row * 1921 + 1, (row + 1) * 1921)
        }
        assertArrayEquals(rgb, restored)
        assertEquals("Auto3\u0000{}", String(chunks.getValue("tEXt")))
        assertArrayEquals(prior, chunks.getValue("odBK"))
        val values = ByteBuffer.wrap(chunks.getValue("odAT")).order(ByteOrder.LITTLE_ENDIAN)
        raw.forEach { assertEquals(it, values.float, 0f) }
    }
}
