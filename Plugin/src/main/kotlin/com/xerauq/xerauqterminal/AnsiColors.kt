package com.xerauq.xerauqterminal

internal data class AnsiStyle(
    val foreground: Int? = null, val background: Int? = null,
    val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false,
    val inverse: Boolean = false
)

internal data class AnsiRun(val start: Int, val end: Int, val style: AnsiStyle)
internal data class TerminalFrame(
    val text: String, val runs: List<AnsiRun> = emptyList(),

    val historyStart: Long = 0, val historyGeneration: Long = 0
)

internal object AnsiColors {
    private val standard = intArrayOf(
        0x000000, 0xcd3131, 0x0dbc79, 0xe5e510, 0x2472c8, 0xbc3fbc, 0x11a8cd, 0xe5e5e5,
        0x666666, 0xf14c4c, 0x23d18b, 0xf5f543, 0x3b8eea, 0xd670d6, 0x29b8db, 0xffffff
    )

    private fun indexed(n: Int): Int? = when (n) {
        in 0..15 -> standard[n]
        in 16..231 -> {
            val k = n - 16;
            val levels = intArrayOf(0, 95, 135, 175, 215, 255)
            (levels[k / 36] shl 16) or (levels[k / 6 % 6] shl 8) or levels[k % 6]
        }

        in 232..255 -> (8 + (n - 232) * 10) * 0x010101
        else -> null
    }

    fun apply(current: AnsiStyle, sequence: String): AnsiStyle {
        val fields = sequence.split(';').flatMap { field ->
            if (':' !in field) listOf(field)
            else {
                val parts = field.split(':')
                if (parts.size == 6 && parts[1] == "2" && (parts[2].isEmpty() || parts[2] == "0"))
                    parts.take(2) + parts.drop(3)
                else if (parts.size == 5 && parts[1] == "2" || parts.size == 3 && parts[1] == "5") parts
                else listOf("invalid")
            }
        }
        var style = current;
        var i = 0
        while (i < fields.size) {
            val code = fields[i++].let { if (it.isEmpty()) 0 else it.toIntOrNull() } ?: continue
            when (code) {
                0 -> style = AnsiStyle()
                1 -> style = style.copy(bold = true)
                3 -> style = style.copy(italic = true)
                4 -> style = style.copy(underline = true)
                7 -> style = style.copy(inverse = true)
                22 -> style = style.copy(bold = false)
                23 -> style = style.copy(italic = false)
                24 -> style = style.copy(underline = false)
                27 -> style = style.copy(inverse = false)
                39 -> style = style.copy(foreground = null)
                49 -> style = style.copy(background = null)
                in 30..37 -> style = style.copy(foreground = indexed(code - 30))
                in 40..47 -> style = style.copy(background = indexed(code - 40))
                in 90..97 -> style = style.copy(foreground = indexed(code - 90 + 8))
                in 100..107 -> style = style.copy(background = indexed(code - 100 + 8))
                38, 48 -> {
                    val mode = fields.getOrNull(i++)?.toIntOrNull()
                    val color = when (mode) {
                        5 -> fields.getOrNull(i++)?.toIntOrNull()?.let(::indexed)
                        2 -> {
                            val rgb = (0..2).map { fields.getOrNull(i++)?.toIntOrNull() }
                            if (rgb.all { it != null && it in 0..255 })
                                (rgb[0]!! shl 16) or (rgb[1]!! shl 8) or rgb[2]!! else null
                        }

                        else -> null
                    }
                    if (color != null) style =
                        if (code == 38) style.copy(foreground = color) else style.copy(background = color)
                }
            }
        }
        return style
    }
}
