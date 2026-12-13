package com.opendarts.platform

// UNVERIFIED: iOS native cannot be compiled on Windows, so nothing in iosMain has been built yet.

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.currentLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

actual fun formatDate(millis: Long, pattern: String, english: Boolean): String {
    val formatter = NSDateFormatter()
    formatter.dateFormat = pattern
    formatter.locale = if (english) NSLocale("en_US") else NSLocale.currentLocale
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))
}

actual fun logInfo(tag: String, message: String) = println("I/$tag: $message")

actual fun logWarn(tag: String, message: String) = println("W/$tag: $message")
