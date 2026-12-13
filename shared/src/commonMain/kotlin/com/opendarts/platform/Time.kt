package com.opendarts.platform

/** Milliseconds since 1970 (UTC), the stamp games and backups are ordered by. */
expect fun currentTimeMillis(): Long

/**
 * [millis] as local time in the given java-style [pattern] ("d MMM, HH:mm"). With [english] false the month names follow the
 * language of the phone; with it true they are always English-US, for text that is exported.
 */
expect fun formatDate(millis: Long, pattern: String, english: Boolean): String
