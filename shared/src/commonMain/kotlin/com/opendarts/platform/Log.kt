package com.opendarts.platform

/** Developer logging: Logcat on Android, the system log on iOS. */
expect fun logInfo(tag: String, message: String)

expect fun logWarn(tag: String, message: String)
