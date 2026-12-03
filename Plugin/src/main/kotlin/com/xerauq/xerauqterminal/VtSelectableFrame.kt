package com.xerauq.xerauqterminal


internal fun vtSelectableFrame(frame: VtFrame): TerminalFrame {
    val text = StringBuilder()
    if (frame.welcomeAfterClear && !frame.alternate) {
        text.append("Xerauq Terminal — Android local shell\nType terminal_help for available commands.\n")
    }
    val runs = ArrayList<AnsiRun>()
    val default = AnsiStyle()
    val lastScreenRow = maxOf(frame.cursorRow, frame.lines.indexOfLast { row ->
        row.any { it.text != " " || it.style != default }
    }).coerceAtMost(frame.lines.lastIndex)
    val rows = (frame.history + frame.lines.take(lastScreenRow + 1)).drop(frame.clearedLeadingRows)
    val wrapped = (frame.historyWrapped + frame.screenWrapped.take(lastScreenRow + 1)).drop(frame.clearedLeadingRows)
    val padding =
        (frame.historyWrapPadding + frame.screenWrapPadding.take(lastScreenRow + 1)).drop(frame.clearedLeadingRows)
    for ((index, row) in rows.withIndex()) {
        val last = if (wrapped.getOrNull(index + 1) == true) row.lastIndex - (padding.getOrNull(index) ?: 0)
        else row.indexOfLast { it.text != " " || it.style != default }
        for (i in 0..last) {
            val cell = row[i]
            if (cell.width == 0) continue
            val start = text.length
            text.append(cell.text)
            val style = if (frame.reverseVideo) cell.style.copy(inverse = !cell.style.inverse) else cell.style
            if (style != default && start < text.length) {
                val previous = runs.lastOrNull()
                if (previous != null && previous.end == start && previous.style == style) {
                    runs[runs.lastIndex] = previous.copy(end = text.length)
                } else runs.add(AnsiRun(start, text.length, style))
            }
        }
        if (index < rows.lastIndex && (frame.alternate || wrapped.getOrNull(index + 1) != true)) {
            text.append('\n')
        }
    }
    return TerminalFrame(text.toString(), runs)
}

internal data class PausedTerminalView(val output: TerminalFrame, val vt: VtFrame?) {
    fun update(live: TerminalFrame, liveVt: VtFrame?): PausedTerminalView =
        PausedTerminalView(retainPausedOutput(output, live), retainPausedVt(vt, liveVt))
}

private const val PAUSED_EXTRA_CHARS = 100_000
private const val PAUSED_EXTRA_ROWS = 4_000
private const val PAUSED_EXTRA_CELLS = 100_000

internal fun retainPausedOutput(previous: TerminalFrame, live: TerminalFrame): TerminalFrame {
    if (previous.historyGeneration != live.historyGeneration) return live
    val missing = live.historyStart - previous.historyStart
    if (missing <= 0 || missing > previous.text.length) return live
    val end = missing.toInt()
    var start = (end - PAUSED_EXTRA_CHARS).coerceAtLeast(0)
    if (start > 0) {
        val nextLine = previous.text.indexOf('\n', start)
        if (nextLine in start until end) start = nextLine + 1
        if (start < end && Character.isLowSurrogate(previous.text[start])) start++
    }
    if (start >= end) return live
    val prefix = previous.text.substring(start, end)
    val styles = ArrayList<AnsiRun>()
    for (run in previous.runs) {
        val left = maxOf(run.start, start)
        val right = minOf(run.end, end)
        if (left < right) styles.add(run.copy(start = left - start, end = right - start))
    }
    styles.addAll(live.runs.map { it.copy(start = it.start + prefix.length, end = it.end + prefix.length) })
    return TerminalFrame(prefix + live.text, styles, previous.historyStart + start, live.historyGeneration)
}

internal fun retainPausedVt(previous: VtFrame?, live: VtFrame?): VtFrame? {
    if (live == null) return null
    if (previous == null) return live
    if (live.alternate && !previous.alternate) return previous
    if (previous.alternate || previous.historyGeneration != live.historyGeneration) return live
    val missing = live.historyStart - previous.historyStart
    if (missing <= 0 || missing > previous.history.size) return live
    val end = missing.toInt()
    var start = end
    var cells = 0
    while (start > 0 && end - start < PAUSED_EXTRA_ROWS) {
        val size = previous.history[start - 1].size
        if (cells + size > PAUSED_EXTRA_CELLS) break
        cells += size; start--
    }
    if (start == end) return live
    val prefixHidden = (previous.clearedLeadingRows - start).coerceIn(0, end - start)
    return live.copy(
        history = previous.history.subList(start, end) + live.history,
        historyStart = previous.historyStart + start,
        historyWrapped = previous.historyWrapped.drop(start).take(end - start) + live.historyWrapped,
        historyWrapPadding = previous.historyWrapPadding.drop(start).take(end - start) + live.historyWrapPadding,
        clearedLeadingRows = prefixHidden + if (prefixHidden == end - start) live.clearedLeadingRows else 0
    )
}

internal fun canResumeTerminalFollow(
    following: Boolean, downward: Boolean,
    value: Int, maximum: Int, layoutCurrent: Boolean, showingCurrentBuffer: Boolean
): Boolean =
    !following && downward && maximum != Int.MAX_VALUE && value == maximum &&
            layoutCurrent && showingCurrentBuffer
