package com.opendarts.testing

import kotlin.math.abs

/*
 * JUnit-style assertions that run on every platform, so the same tests execute on the JVM and on iOS.
 * The argument order is JUnit's (message first), which is what the existing tests were written against.
 */

private fun describe(message: String?, expected: Any?, actual: Any?): String =
    (if (message.isNullOrEmpty()) "" else "$message ") + "expected:<$expected> but was:<$actual>"

fun assertEquals(expected: Any?, actual: Any?) = assertEquals(null, expected, actual)

fun assertEquals(message: String?, expected: Any?, actual: Any?) {
    if (expected != actual) throw AssertionError(describe(message, expected, actual))
}

fun assertEquals(expected: Long, actual: Long) = assertEquals(null, expected, actual)

fun assertEquals(message: String?, expected: Long, actual: Long) {
    if (expected != actual) throw AssertionError(describe(message, expected, actual))
}

fun assertEquals(expected: Double, actual: Double, delta: Double) = assertEquals(null, expected, actual, delta)

fun assertEquals(message: String?, expected: Double, actual: Double, delta: Double) {
    val same = expected == actual || abs(expected - actual) <= delta
    if (!same) throw AssertionError(describe(message, expected, actual))
}

fun assertEquals(expected: Float, actual: Float, delta: Float) = assertEquals(null, expected, actual, delta)

fun assertEquals(message: String?, expected: Float, actual: Float, delta: Float) {
    val same = expected == actual || abs(expected - actual) <= delta
    if (!same) throw AssertionError(describe(message, expected, actual))
}

fun assertNotEquals(unexpected: Any?, actual: Any?) {
    if (unexpected == actual) throw AssertionError("Values should be different. Actual: $actual")
}

fun assertTrue(condition: Boolean) = assertTrue(null, condition)

fun assertTrue(message: String?, condition: Boolean) {
    if (!condition) throw AssertionError(message ?: "expected true but was false")
}

fun assertFalse(condition: Boolean) = assertFalse(null, condition)

fun assertFalse(message: String?, condition: Boolean) {
    if (condition) throw AssertionError(message ?: "expected false but was true")
}

fun assertNull(actual: Any?) = assertNull(null, actual)

fun assertNull(message: String?, actual: Any?) {
    if (actual != null) throw AssertionError((if (message.isNullOrEmpty()) "" else "$message ") + "expected null, but was:<$actual>")
}

fun assertNotNull(actual: Any?) = assertNotNull(null, actual)

fun assertNotNull(message: String?, actual: Any?) {
    if (actual == null) throw AssertionError(message ?: "expected not null")
}
