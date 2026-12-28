package com.opendarts.ui.camera

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Lossless RGB with PNG text metadata and optional private little-endian float output. */
internal object ProbePng {
    fun encode(rgb: ByteArray, json: String, raw: FloatArray?, previous: ByteArray? = null): ByteArray {
        require(rgb.size == 640 * 640 * 3)
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun chunk(type: String, data: ByteArray) {
            val name = type.toByteArray(Charsets.US_ASCII)
            out.writeInt(data.size)
            out.write(name)
            out.write(data)
            out.writeInt(CRC32().apply { update(name); update(data) }.value.toInt())
        }
        out.writeLong(0x89504E470D0A1A0AUL.toLong())
        chunk("IHDR", ByteBuffer.allocate(13).putInt(640).putInt(640).put(8).put(2).array())
        chunk("tEXt", ("Auto3\u0000" + json).toByteArray(Charsets.ISO_8859_1))
        if (raw != null) {
            val buffer = ByteBuffer.allocate(raw.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asFloatBuffer().put(raw)
            chunk("odAT", buffer.array())
        }
        if (previous != null) {
            require(previous.size == 640 * 640)
            chunk("odBK", previous)
        }
        val compressed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            DeflaterOutputStream(compressed, deflater).use { stream ->
                for (y in 0 until 640) {
                    stream.write(0)
                    stream.write(rgb, y * 1920, 1920)
                }
            }
        } finally {
            deflater.end()
        }
        chunk("IDAT", compressed.toByteArray())
        chunk("IEND", byteArrayOf())
        return bytes.toByteArray()
    }
}
