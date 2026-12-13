package com.opendarts.platform

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun formatDate(millis: Long, pattern: String, english: Boolean): String =
    SimpleDateFormat(pattern, if (english) Locale.US else Locale.getDefault()).format(Date(millis))
