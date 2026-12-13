@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import com.opendarts.session.TextFile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

/** Bytes to and from the NSData the Swift bridges use; every copy is a real copy, so neither side holds the other's memory. */
fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

fun NSData.toByteArray(): ByteArray {
    val count = length.toInt()
    val out = ByteArray(count)
    if (count > 0) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

/** The bytes as 32-bit floats in the machine's order (the Swift side writes them that way). */
fun NSData.toFloatArray(): FloatArray {
    val count = length.toInt() / 4
    val out = FloatArray(count)
    if (count > 0) out.usePinned { memcpy(it.addressOf(0), bytes, (count * 4).convert()) }
    return out
}

/** 16-bit samples as little-endian bytes, which is what the iPhone expects in a WAV. */
fun ShortArray.toLittleEndianNSData(): NSData {
    val bytes = ByteArray(size * 2)
    for (i in indices) {
        bytes[2 * i] = (this[i].toInt() and 0xFF).toByte()
        bytes[2 * i + 1] = ((this[i].toInt() shr 8) and 0xFF).toByte()
    }
    return bytes.toNSData()
}

/** A file in the app's private Application Support folder. */
class IosTextFile(private val name: String) : TextFile {
    private val directory: String? = (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String)
        ?.let { "$it/OpenDarts" }

    private val path: String? get() = directory?.let { "$it/$name" }

    override fun read(): String? = path?.let { NSData.dataWithContentsOfFile(it)?.toByteArray()?.decodeToString() }

    override fun write(text: String) {
        val dir = directory ?: return
        val file = path ?: return
        NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        text.encodeToByteArray().toNSData().writeToFile(file, atomically = true)
    }
}
