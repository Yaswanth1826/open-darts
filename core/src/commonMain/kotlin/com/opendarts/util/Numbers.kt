package com.opendarts.util

import kotlin.math.abs
import kotlin.math.floor

private const val DEGREES_TO_RADIANS = 0.017453292519943295
private const val RADIANS_TO_DEGREES = 57.29577951308232

/** The same constants java.lang.Math uses, so the results are identical to what the JVM gave before the code was shared. */
fun toRadians(degrees: Double): Double = degrees * DEGREES_TO_RADIANS

fun toDegrees(radians: Double): Double = radians * RADIANS_TO_DEGREES

private val POWERS_OF_TEN = longArrayOf(1, 10, 100, 1_000, 10_000, 100_000, 1_000_000)

/** The number with [decimals] digits after the point, halves rounded up, whatever the language of the phone is: 12.345 gives "12.3" and 7.0 gives "7.0". */
fun Double.fixed(decimals: Int): String {
    if (isNaN() || isInfinite()) return toString()
    val scale = POWERS_OF_TEN[decimals]
    val scaled = floor(abs(this) * scale + 0.5)
    if (scaled >= 9.0e15) return toString()
    val digits = scaled.toLong().toString().padStart(decimals + 1, '0')
    val text = if (decimals == 0) digits else digits.dropLast(decimals) + "." + digits.takeLast(decimals)
    return if (this < 0) "-$text" else text
}

fun Float.fixed(decimals: Int): String = toDouble().fixed(decimals)
