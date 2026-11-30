package com.xerauq.xerauqterminal

import kotlin.math.roundToInt


internal object GlassStrength {
    fun radius(position: Float): Int {
        val p = position.coerceIn(0f, 1f)
        return (if (p <= 0.5f) p * 30f else 15f + (p - 0.5f) * 270f).roundToInt()
    }

    fun sliderPosition(radius: Int): Float {
        val r = radius.coerceIn(0, 150)
        return if (r <= 15) r / 30f else 0.5f + (r - 15) / 270f
    }

    fun snapshotAlpha(radius: Int): Int = (radius.coerceIn(0, 20) * 255f / 20f).roundToInt()
}
