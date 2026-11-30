package com.xerauq.xerauqterminal

import kotlin.math.roundToInt


internal object GlassBoxBlur {
    fun blur(pixels: IntArray, width: Int, height: Int, radius: Float): IntArray {
        require(width > 0 && height > 0 && pixels.size == width * height)
        if (radius <= 0f) return pixels.copyOf()
        val r = (radius / 2f).coerceIn(0f, maxOf(width, height).toFloat())
        val src = pixels.copyOf()
        val dst = IntArray(src.size)
        repeat(3) {
            pass(src, dst, width, height, r, true)
            pass(dst, src, width, height, r, false)
        }
        return src
    }

    private fun pass(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Float, horizontal: Boolean) {
        val length = if (horizontal) width else height
        val lines = if (horizontal) height else width
        val stride = if (horizontal) 1 else width
        val whole = radius.toInt()
        // Fractional outer taps preserve smooth slider changes after downsampling.
        val fraction = ((radius - whole) * 256f).roundToInt()
        val divisor = (2 * whole + 1) * 256 + 2 * fraction
        for (line in 0 until lines) {
            val base = if (horizontal) line * width else line
            var a = 0;
            var r = 0;
            var g = 0;
            var b = 0
            fun pixel(i: Int): Int = src[base + i.coerceIn(0, length - 1) * stride]
            fun add(c: Int, sign: Int) {
                a += sign * (c ushr 24)
                r += sign * ((c ushr 16) and 255)
                g += sign * ((c ushr 8) and 255)
                b += sign * (c and 255)
            }
            for (i in -whole..whole) add(pixel(i), 1)
            for (i in 0 until length) {
                val left = pixel(i - whole - 1)
                val right = pixel(i + whole + 1)
                fun channel(sum: Int, shift: Int): Int = (sum * 256 + fraction *
                        (((left ushr shift) and 255) + ((right ushr shift) and 255)) + divisor / 2) / divisor
                dst[base + i * stride] = (channel(a, 24) shl 24) or
                        (channel(r, 16) shl 16) or (channel(g, 8) shl 8) or channel(b, 0)
                add(pixel(i - whole), -1)
                add(pixel(i + whole + 1), 1)
            }
        }
    }
}
