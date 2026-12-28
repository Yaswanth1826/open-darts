package com.opendarts.vision.ml

import kotlin.math.abs

/** Short history in board coordinates. A wakeup requests inference, never a score. */
class VideoActivity {
    private class View(val pixels: ByteArray, val time: Long)
    private val frames = ArrayDeque<View>()
    private var onset: Long? = null
    private var lastChange = 0L

    fun reset() {
        frames.clear()
        onset = null
    }

    fun observe(view: ByteArray, time: Long): Long? {
        require(view.size == 96 * 96)
        if (frames.isNotEmpty() && time - frames.last().time !in 0..500) reset()
        while (frames.isNotEmpty() && time - frames.first().time > 350) frames.removeFirst()
        if (frames.isNotEmpty()) {
            val old = frames.first().pixels
            var delta = 0
            for (i in view.indices) delta += (view[i].toInt() and 255) - (old[i].toInt() and 255)
            val exposure = delta / view.size
            var changed = 0
            for (i in view.indices) {
                val d = (view[i].toInt() and 255) - (old[i].toInt() and 255) - exposure
                if (abs(d) >= 38) changed++
            }
            if (changed >= 9) {
                if (onset == null) onset = time
                lastChange = time
            }
        }
        if (time - lastChange > 400) onset = null
        if (frames.size == 6) frames.removeFirst()
        frames.addLast(View(view, time))
        return onset
    }
}
