package com.xerauq.xerauqterminal


internal class TerminalOutput {
    private val text = StringBuilder()
    private val styles = ArrayList<AnsiStyle>()
    private val defaultStyle = AnsiStyle()
    private var style = defaultStyle
    private var cachedFrame: TerminalFrame? = null
    private var historyStart = 0L
    private var historyGeneration = 0L
    private fun trimStyles(start: Int, end: Int) {
        if (TerminalUpgradeFlags.ANSI_COLORS) styles.subList(start, end).clear()
    }

    @Synchronized
    fun frame(): TerminalFrame {
        cachedFrame?.let { return it }
        val runs = ArrayList<AnsiRun>()
        var i = 0
        while (i < styles.size) {
            val start = i
            val value = styles[i++]
            while (i < styles.size && styles[i] == value) i++
            if (value != defaultStyle) runs.add(AnsiRun(start, i, value))
        }
        return TerminalFrame(snapshot(), runs, historyStart, historyGeneration).also { cachedFrame = it }
    }

    private var cursor = 0
    private var lineStart = 0
    private var mode = 0
    private val sequence = StringBuilder()
    private var cached: String? = ""
    private var welcomeWritten = false
    private var idlePrompt: String? = null
    private var vtClearPrompt: String? = null
    private var vtPromptTextWritten = false
    @Synchronized
    fun promptForVtClear(): String? = idlePrompt ?: vtClearPrompt
    @Synchronized
    fun currentCommandPrompt(): String? = idlePrompt
    private fun completePrompt(): String? = if (vtPromptTextWritten && cursor == text.length &&
        text.length - lineStart in 4..8192 && text[lineStart] == '/' &&
        (text.endsWith(" $ ") || text.endsWith(" # "))
    ) text.substring(lineStart) else null

    private val welcome = "Xerauq Terminal — Android local shell\nType terminal_help for available commands.\n"

    @Synchronized
    fun clear() {
        historyStart = 0; historyGeneration++
        text.setLength(0); styles.clear(); style = defaultStyle; cachedFrame = null; cursor = 0; lineStart = 0; mode = 0
        sequence.setLength(0); cached = ""; idlePrompt = null; vtClearPrompt = null; vtPromptTextWritten = false
    }

    @Synchronized
    fun showWelcome() {
        if (!welcomeWritten) {
            welcomeWritten = true
            append(welcome)
        }
    }

    @Synchronized
    fun markInput() {
        idlePrompt = null; vtClearPrompt = null; vtPromptTextWritten = false
    }

    @Synchronized
    fun clearToWelcome(verifiedVtPrompt: String? = null) {
        val prompt = verifiedVtPrompt ?: idlePrompt
        val previousVtPrompt = vtClearPrompt
        clear()
        welcomeWritten = true
        append(welcome)
        if (prompt != null) append(prompt)
        vtClearPrompt = prompt ?: previousVtPrompt
        vtPromptTextWritten = false
    }

    @Synchronized
    fun snapshot(): String = cached ?: text.toString().also { cached = it }
    @Synchronized
    fun append(chunk: String) {
        cached = null; cachedFrame = null
        for (c in chunk) {
            when (mode) {
                1 -> {
                    mode = when (c) {
                        '[' -> 2; ']' -> 3; else -> 0
                    }; sequence.setLength(0); continue
                }

                2 -> {
                    if (c in '@'..'~') {
                        applyCsi(c); mode = 0
                    } else if (sequence.length < 80) sequence.append(c) else mode = 0; continue
                }

                3 -> {
                    if (c == '\u0007') mode = 0 else if (c == '\u001b') mode = 4; continue
                }

                4 -> {
                    mode = if (c == '\\') 0 else 3; continue
                }
            }
            when (c) {
                '\u001b' -> mode = 1
                '\r' -> {
                    completePrompt()?.let { vtClearPrompt = it }; vtPromptTextWritten = false; cursor = lineStart
                }

                '\n' -> {
                    completePrompt()?.let { vtClearPrompt = it }; vtPromptTextWritten = false; cursor =
                        text.length; text.append('\n'); if (TerminalUpgradeFlags.ANSI_COLORS) styles.add(defaultStyle); cursor++; lineStart =
                        cursor
                }

                '\b' -> if (cursor > lineStart) cursor--
                '\t' -> {
                    val n = 8 - (cursor - lineStart) % 8; repeat(n) { put(' ') }
                }

                else -> if (c >= ' ' && c != '\u007f') {
                    put(c); vtPromptTextWritten = true
                }
            }
        }
        if (text.length > 100_000) {
            val end = text.indexOf("\n", text.length - 80_000).let { if (it < 0) text.length - 80_000 else it + 1 }
            historyStart += end.toLong()
            trimStyles(0, end); text.delete(0, end); cursor = (cursor - end).coerceAtLeast(0); lineStart =
                (lineStart - end).coerceAtLeast(0)
        }
        idlePrompt = if (cursor == text.length && text.length - lineStart >= 4 &&
            text[lineStart] == '/' && (text.endsWith(" $ ") || text.endsWith(" # ")) &&
            (idlePrompt != null || chunk.any { it >= ' ' && it != '\u007f' })
        ) {
            text.substring(lineStart)
        } else null
        completePrompt()?.let { vtClearPrompt = it }
    }

    private fun put(c: Char) {
        if (cursor < text.length) {
            text.setCharAt(cursor, c)
            if (TerminalUpgradeFlags.ANSI_COLORS) styles[cursor] = style
        } else {
            text.append(c)
            if (TerminalUpgradeFlags.ANSI_COLORS) styles.add(style)
        }
        cursor++
    }

    private fun applyCsi(c: Char) {
        val n = sequence.toString().substringBefore(';').toIntOrNull() ?: 0
        when (c) {
            'm' -> if (TerminalUpgradeFlags.ANSI_COLORS) style = AnsiColors.apply(style, sequence.toString())
            'K' -> when (n) {
                0 -> {
                    trimStyles(cursor, text.length); text.delete(cursor, text.length)
                }

                1 -> {
                    for (i in lineStart until minOf(cursor + 1, text.length)) {
                        text.setCharAt(i, ' '); if (TerminalUpgradeFlags.ANSI_COLORS) styles[i] = style
                    }
                }

                2 -> {
                    trimStyles(lineStart, text.length); text.delete(lineStart, text.length); cursor = lineStart
                }
            }

            'J' -> if (n == 2 || n == 3) {
                historyStart = 0; historyGeneration++; text.setLength(0); styles.clear(); cursor = 0; lineStart = 0
            }

            'D' -> cursor = (cursor - n.coerceAtLeast(1)).coerceAtLeast(lineStart)
            'C' -> repeat(n.coerceIn(1, 1000)) { if (cursor < text.length) cursor++ else put(' ') }
            'G' -> cursor = lineStart + (n.coerceAtLeast(1) - 1).coerceAtMost(text.length - lineStart)
        }
    }
}
