package com.opendarts.ui.camera

import com.opendarts.geometry.Homography

/** UI advice only. Sample inside the scoring area so a dark wall cannot trigger the warning. */
internal class BoardHealth {
    private var previous: String? = null
    private var streak = 0

    fun check(fit: Homography?, width: Int, height: Int, uncertaintyMm: Double, luma: (Int, Int) -> Int): String? {
        var count = 0
        var sum = 0
        if (fit != null) {
            for (y in -5..5) for (x in -5..5) {
                if (x * x + y * y > 25) continue
                val p = fit.apply(x * 32.0, y * 32.0)
                if (p.x >= 0 && p.x < width && p.y >= 0 && p.y < height) {
                    count++
                    sum += luma(p.x.toInt(), p.y.toInt())
                }
            }
        }
        val warning = when {
            fit == null -> null
            count >= 40 && sum < count * 40 -> "Board too dark · add light"
            count >= 40 && sum > count * 215 -> "Board too bright · reduce glare"
            uncertaintyMm >= 4.0 -> "Unstable calibration · steady the phone"
            else -> null
        }
        streak = if (previous == warning) streak + 1 else 1
        previous = warning
        return warning.takeIf { streak >= 3 }
    }
}
