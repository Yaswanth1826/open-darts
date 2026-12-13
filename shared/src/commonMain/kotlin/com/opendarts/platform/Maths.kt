package com.opendarts.platform

import kotlin.math.floor

/** What java.lang.Math.round gave: halves round up. */
fun roundHalfUp(x: Double): Long = floor(x + 0.5).toLong()
