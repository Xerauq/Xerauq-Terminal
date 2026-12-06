package com.xerauq.xerauqterminal

internal data class VtCell(val text: String = " ", val style: AnsiStyle = AnsiStyle(), val width: Int = 1)
internal data class VtFrame(
    val rows: Int, val columns: Int, val lines: List<List<VtCell>>,
    val cursorRow: Int, val cursorColumn: Int, val cursorVisible: Boolean, val alternate: Boolean,
    val applicationCursor: Boolean, val applicationKeypad: Boolean,
    val history: List<List<VtCell>> = emptyList(),
    val historyStart: Long = 0, val historyGeneration: Long = 0,
    val clearedLeadingRows: Int = 0,
    val welcomeAfterClear: Boolean = false,
    val mouseMode: Int = 0, val sgrMouse: Boolean = false,
    val bracketedPaste: Boolean = false, val focusReporting: Boolean = false,
    val cursorStyle: Int = 0, val reverseVideo: Boolean = false,
    val backspaceSendsBs: Boolean = false,
    val historyWrapped: List<Boolean> = emptyList(), val screenWrapped: List<Boolean> = emptyList(),
    val historyWrapPadding: List<Int> = emptyList(), val screenWrapPadding: List<Int> = emptyList()
)

internal class VtScreen(rows: Int, columns: Int) {
    private var rows = rows.coerceIn(1, 256)
    private var columns = columns.coerceIn(1, 512)

    private class ScreenRow(
        cells: Collection<VtCell>, var wrappedFromPrevious: Boolean = false,
        var clearedPadding: Boolean = false, var wrapPadding: Int = 0
    ) :
    ArrayList<VtCell>(cells)

    private class Buffer(
        var lines: MutableList<ScreenRow>, var row: Int = 0, var col: Int = 0,
        var savedRow: Int = 0, var savedCol: Int = 0, var savedStyle: AnsiStyle = AnsiStyle(),
        var savedOrigin: Boolean = false, var savedWrap: Boolean = true, var savedG0: Boolean = false,
        var savedG1: Boolean = false, var savedShift: Boolean = false,
        var pendingWrap: Boolean = false, var savedPendingWrap: Boolean = false,
        var marginTop: Int = 0, var marginBottom: Int = 0
    )

    private fun blankLine(style: AnsiStyle = AnsiStyle()) = ScreenRow(List(columns) { VtCell(style = style) })
    private fun clearedLine() = blankLine().apply { clearedPadding = true }
    private fun fresh() = Buffer(MutableList(rows) { blankLine() }, marginBottom = rows - 1)
    private val primaryHistory = java.util.ArrayDeque<ScreenRow>()
    private var historyCells = 0
    private var historyStart = 0L
    private var historyGeneration = 0L
    private var welcomeAfterClear = false
    private var primary = fresh()
    private var alternate = fresh()
    private var alt = false
    private val b get() = if (alt) alternate else primary
    private var style = AnsiStyle()
    private var top = 0
    private var bottom = this.rows - 1
    private var origin = false
    private var wrap = true
    private var insert = false
    private var newline = false
    private var visible = true
    private var applicationCursor = false
    private var applicationKeypad = false
    private var mouseMode = 0
    private var sgrMouse = false
    private var bracketedPaste = false
    private var focusReporting = false
    private var cursorStyle = 0
    private var reverseVideo = false
    private var backspaceSendsBs = false
    private var clusterOpen = false
    private var clusterColumn = -1
    private var stringIsOsc = false
    private var g0 = false
    private var g1 = false
    private var shift = false
    private var tabs = BooleanArray(this.columns) { it > 0 && it % 8 == 0 }
    private var mode = 0
    private var charsetTarget = 0
    private val seq = StringBuilder()
    private var highSurrogate: Char? = null
    private var cached: VtFrame? = null
    @Synchronized
    fun frame(): VtFrame = cached ?: VtFrame(
        rows, columns, b.lines.map { it.toList() }, b.row, b.col,
        visible, alt, applicationCursor, applicationKeypad,
        if (alt) emptyList() else primaryHistory.toList(), historyStart, historyGeneration,
        if (alt) 0 else (primaryHistory.asSequence() + b.lines.asSequence())
        .takeWhile { it.clearedPadding && it.all { cell -> cell == VtCell() } }.count(),
        !alt && welcomeAfterClear, mouseMode, sgrMouse, bracketedPaste, focusReporting,
        cursorStyle, reverseVideo, backspaceSendsBs,
        if (alt) emptyList() else primaryHistory.map { it.wrappedFromPrevious }, b.lines.map { it.wrappedFromPrevious },
        if (alt) emptyList() else primaryHistory.map { it.wrapPadding }, b.lines.map { it.wrapPadding }
    ).also { cached = it }

    @Synchronized
    fun commandPrompt(observedPrompt: String? = null): String? {
        if (alt || mouseMode != 0 || applicationCursor || applicationKeypad) return null

        if (observedPrompt != null && isPathPrompt(observedPrompt)) {
            return observedPrompt.trimEnd(' ') + " "
        }

        val line = logicalCursorText()
        return if (isPathPrompt(line)) line.trimEnd(' ') + " " else null
    }

    @Synchronized
    fun clearDisplay(observedPrompt: String? = null): String? {
        var confirmedPrompt: String? = null

        if (alt) {
            for (r in b.lines.indices) if (r != b.row) b.lines[r] = blankLine()
        } else if (observedPrompt != null && isPathPrompt(observedPrompt) && !hasCompletePrompt(observedPrompt) && restorePromptForClear(
                observedPrompt
            )
        ) {
            confirmedPrompt = observedPrompt.trimEnd(' ') + " "
        } else {
            if (!alt) {
                val logical = logicalCursorText()
                confirmedPrompt = when {
                    observedPrompt != null && isPathPrompt(observedPrompt) && logical.trimEnd(' ') == observedPrompt.trimEnd(
                        ' '
                    ) -> observedPrompt.trimEnd(' ') + " "

                    isPathPrompt(logical) -> logical.trimEnd(' ') + " "
                    else -> null
                }
                if (confirmedPrompt != null) {
                    val cursorEnd = b.col + if (b.pendingWrap) 1 else 0
                    for (c in cursorEnd until columns) b.lines[b.row][c] = VtCell()
                }
            }
            var first = b.row
            while (first > 0 && b.lines[first].wrappedFromPrevious) first--
            var last = b.row
            while (last + 1 < rows && b.lines[last + 1].wrappedFromPrevious) last++
            val prefix = ArrayList<ScreenRow>()
            if (first == 0 && b.lines[0].wrappedFromPrevious) {
                val older = primaryHistory.descendingIterator()
                while (older.hasNext()) {
                    val line = older.next()
                    prefix.add(line)
                    if (!line.wrappedFromPrevious) break
                }
                prefix.reverse()
            }
            for (r in b.lines.indices) if (r !in first..last) b.lines[r] = clearedLine()
            clearHistory()
            for (line in prefix) rememberLine(line)
        }
        if (!alt) welcomeAfterClear = true
        clusterOpen = false; cached = null
        return confirmedPrompt
    }

    private fun logicalCursorText(): String {
        val lines = primaryHistory.toList() + b.lines
        val index = primaryHistory.size + b.row
        var first = index
        while (first > 0 && lines[first].wrappedFromPrevious) first--
        return (first..index).joinToString("") { i ->
            val line = lines[i]
            val end = if (i == index) (b.col + if (b.pendingWrap) 1 else 0).coerceIn(0, line.size) else line.size
            line.take(end).joinToString("") { it.text }
        }
    }

    private fun hasCompletePrompt(prompt: String): Boolean =
    logicalCursorText().trimEnd(' ') == prompt.trimEnd(' ')

    private fun isPathPrompt(value: String): Boolean {
        val text = value.trimEnd(' ')
        return text.length in 3..8191 && text.startsWith('/') &&
        (text.endsWith(" $") || text.endsWith(" #")) && text.all { it in ' '..'~' }
    }

    private fun restorePromptForClear(prompt: String): Boolean {
        if (prompt.length !in 4..8192 || !prompt.startsWith('/') ||
            !(prompt.endsWith(" $ ") || prompt.endsWith(" # ")) ||
            prompt.any { it !in ' '..'~' }
        ) return false
        val cursorLine = b.lines[b.row]
        val cursorEnd = b.col + if (b.pendingWrap) 1 else 0
        val rowText = cursorLine.take(cursorEnd).joinToString("") { it.text }.trimEnd(' ')
        val full = prompt.trimEnd(' ')

        if (rowText.isNotEmpty()) {
            if (!full.endsWith(rowText) || rowText.last() !in "$#") return false
            val expectedColumn = (rowText.length + 1).coerceAtMost(columns - 1)
            if (b.col != expectedColumn && !(b.pendingWrap && b.col == columns - 1)) return false
        } else {
            if (b.col != 0) return false
            val preceding = if (b.row > 0) b.lines[b.row - 1] else primaryHistory.peekLast()
            val tail = preceding?.joinToString("") { it.text }?.trimEnd(' ') ?: return false
            if (tail.isEmpty() || !full.endsWith(tail) || tail.last() !in "$#") return false
        }
        val missing = if (rowText.isEmpty()) full else full.dropLast(rowText.length)
        if (missing.isEmpty()) {
            for (c in cursorEnd until columns) cursorLine[c] = VtCell()
            return false
        }
        val prefixRows = missing.chunked(columns).mapIndexed { index, part ->
            ScreenRow(
                List(columns) { c -> VtCell(if (c < part.length) part[c].toString() else " ") },
                wrappedFromPrevious = index > 0
            )
        }
        if (rowText.isNotEmpty()) {
            for (c in cursorEnd until columns) cursorLine[c] = VtCell()
            cursorLine.wrappedFromPrevious = missing.length % columns == 0
        }
        for (r in b.lines.indices) if (r != b.row) b.lines[r] = clearedLine()
        clearHistory()
        val onScreen = minOf(b.row, prefixRows.size)
        val inHistory = prefixRows.size - onScreen
        for (r in 0 until inHistory) rememberLine(prefixRows[r])
        for (r in 0 until onScreen) b.lines[b.row - onScreen + r] = prefixRows[inHistory + r]

        return true
    }

    @Synchronized
    fun resize(newRows: Int, newColumns: Int) {
        val nr = newRows.coerceIn(1, 256)
        val nc = newColumns.coerceIn(1, 512)
        if (nr == rows && nc == columns) return
        fun resizeBuffer(buf: Buffer) {
            val drop = (buf.row - nr + 1).coerceAtLeast(0).coerceAtMost(buf.lines.size)
            repeat(drop) {
                val removed = buf.lines.removeAt(0)
                if (buf === primary) rememberLine(removed)
            }; buf.row -= drop; buf.savedRow -= drop
            while (buf.lines.size > nr) buf.lines.removeAt(buf.lines.lastIndex)
            for (line in buf.lines) {
                while (line.size > nc) line.removeAt(line.lastIndex)
                while (line.size < nc) line.add(VtCell())
                repair(line)
            }
            if (buf === primary && nr > rows) {
                repeat(minOf(nr - buf.lines.size, primaryHistory.size)) {
                    val saved = primaryHistory.removeLast().also { historyCells -= it.size }
                    val line =
                    ScreenRow(saved.take(nc), saved.wrappedFromPrevious, saved.clearedPadding, saved.wrapPadding)
                    while (line.size < nc) line.add(VtCell())
                    repair(line); buf.lines.add(0, line); buf.row++; buf.savedRow++
                }
            }
            while (buf.lines.size < nr) buf.lines.add(ScreenRow(List(nc) { VtCell() }))
            buf.row = buf.row.coerceIn(0, nr - 1); buf.col = buf.col.coerceIn(0, nc - 1)
            buf.savedRow = buf.savedRow.coerceIn(0, nr - 1); buf.savedCol = buf.savedCol.coerceIn(0, nc - 1)
            if (nc != columns) {
                buf.pendingWrap = false; buf.savedPendingWrap = false; buf.lines.forEach { it.wrapPadding = 0 }
            }
        }
        if (nc != columns) reflowPrimary(nr, nc) else resizeBuffer(primary)
        resizeBuffer(alternate)
        val oldTabs = tabs; tabs = BooleanArray(nc) { if (it < oldTabs.size) oldTabs[it] else it > 0 && it % 8 == 0 }
        rows = nr; columns = nc; top = 0; bottom = nr - 1
        primary.marginTop = 0; primary.marginBottom = nr - 1
        alternate.marginTop = 0; alternate.marginBottom = nr - 1
        clusterOpen = false; cached = null
    }

    private fun reflowPrimary(nr: Int, nc: Int) {
        val blank = VtCell()
        val oldHistorySize = primaryHistory.size
        val cursorIndex = oldHistorySize + primary.row
        val savedIndex = oldHistorySize + primary.savedRow
        val last = maxOf(primary.row, primary.savedRow, primary.lines.indexOfLast { line ->
                line.any { it != blank }
        })
        val source = primaryHistory.toList() + primary.lines.take(last + 1)
        val result = ArrayList<ScreenRow>()
        var cursorRow = 0
        var cursorCol = 0
        var cursorPending = false
        var savedRow = 0
        var savedCol = 0
        var start = 0
        while (start < source.size) {
            var end = start + 1
            while (end < source.size && source[end].wrappedFromPrevious) end++
            val logical = ArrayList<VtCell>()
            var cursorOffset = -1
            var savedOffset = -1
            for (i in start until end) {
                val line = source[i]
                if (i == cursorIndex) cursorOffset = logical.size + primary.col + if (primary.pendingWrap) 1 else 0
                if (i == savedIndex) savedOffset = logical.size + primary.savedCol
                val used = if (i + 1 < end) line.size - line.wrapPadding else maxOf(
                    line.indexOfLast { it != blank } + 1,
                    if (i == cursorIndex) primary.col + if (primary.pendingWrap) 1 else 0 else 0,
                    if (i == savedIndex) primary.savedCol else 0
                ).coerceAtMost(line.size)
                logical.addAll(line.take(used))
            }
            var row = ScreenRow(
                List(nc) { blank }, source[start].wrappedFromPrevious,
                clearedPadding = end == start + 1 && source[start].clearedPadding
            )
            result.add(row)
            var col = 0
            fun nextRow() {
                row = ScreenRow(List(nc) { blank }, true); result.add(row); col = 0
            }

            fun record(offset: Int, width: Int) {
                if (cursorOffset in offset until offset + width) {
                    cursorRow = result.lastIndex; cursorCol = (col + cursorOffset - offset).coerceAtMost(nc - 1)
                }
                if (savedOffset in offset until offset + width) {
                    savedRow = result.lastIndex; savedCol = (col + savedOffset - offset).coerceAtMost(nc - 1)
                }
            }

            var i = 0
            while (i < logical.size) {
                val cell = logical[i]
                val oldWidth = if (cell.width == 2 && i + 1 < logical.size && logical[i + 1].width == 0) 2 else 1
                val width = minOf(oldWidth, nc)
                if (col + width > nc) {
                    row.wrapPadding = nc - col; nextRow()
                }
                record(i, oldWidth)
                row[col] = when (cell.width) {
                    0 -> VtCell(style = cell.style)
                    width -> cell
                    else -> cell.copy(width = width)
                }
                if (width == 2) row[col + 1] = logical[i + 1]
                col += width; i += oldWidth
            }
            if (cursorOffset == logical.size) {
                cursorRow = result.lastIndex; cursorCol = col.coerceAtMost(nc - 1)
                cursorPending = col == nc && wrap
            }
            if (savedOffset == logical.size) {
                savedRow = result.lastIndex; savedCol = col.coerceAtMost(nc - 1)
            }
            start = end
        }
        val first = (result.size - nr).coerceAtLeast(0).coerceAtMost(cursorRow)
        clearHistory()
        for (i in 0 until first) rememberLine(result[i])
        primary.lines = result.subList(first, minOf(first + nr, result.size)).toMutableList()
        while (primary.lines.size < nr) primary.lines.add(ScreenRow(List(nc) { blank }))
        primary.row = (cursorRow - first).coerceIn(0, nr - 1)
        primary.col = cursorCol
        primary.savedRow = (savedRow - first).coerceIn(0, nr - 1)
        primary.savedCol = savedCol
        primary.pendingWrap = cursorPending
        primary.savedPendingWrap = false
    }

    private fun repair(line: MutableList<VtCell>) {
        for (i in line.indices) {
            if (line[i].width == 2 && (i + 1 >= line.size || line[i + 1].width != 0)) line[i] = VtCell()
            if (line[i].width == 0 && (i == 0 || line[i - 1].width != 2)) line[i] = VtCell()
        }
    }

    private fun eraseCell(line: MutableList<VtCell>, col: Int) {
        if (col !in line.indices) return
        if (line[col].width == 0 && col > 0) line[col - 1] = VtCell(style = style)
        if (line[col].width == 2 && col + 1 < columns) line[col + 1] = VtCell(style = style)
        line[col] = VtCell(style = style)
    }

    private fun erase(row: Int, from: Int, to: Int) {
        if (from > to) return
        val line = b.lines[row]
        if (from <= 0 && to >= columns - 1) {
            line.wrappedFromPrevious = false; line.wrapPadding = 0
        }
        for (i in from.coerceAtLeast(0)..to.coerceAtMost(columns - 1)) eraseCell(line, i)
    }

    private fun clearHistory() {
        primaryHistory.clear(); historyCells = 0; historyStart = 0; historyGeneration++
    }

    private fun rememberLine(line: ScreenRow) {
        primaryHistory.addLast(
            ScreenRow(
                line,
                line.wrappedFromPrevious,
                line.clearedPadding,
                line.wrapPadding
            )
        ); historyCells += line.size
        while (primaryHistory.size > 4000 || (primaryHistory.size > 256 && historyCells > 100_000)) {
            historyCells -= primaryHistory.removeFirst().size; historyStart++
        }
    }

    private fun scrollUp(count: Int) {
        repeat(count.coerceIn(0, bottom - top + 1)) {
            val removed = b.lines.removeAt(top)
            if (!alt && top == 0 && bottom == rows - 1) rememberLine(removed)
            b.lines.add(bottom, blankLine(style))
        }
    }

    private fun scrollDown(count: Int) {
        repeat(count.coerceIn(0, bottom - top + 1)) { b.lines.removeAt(bottom); b.lines.add(top, blankLine(style)) }
    }

    private fun index(softWrap: Boolean = false) {
        b.pendingWrap = false
        if (b.row == bottom) scrollUp(1) else b.row = (b.row + 1).coerceAtMost(rows - 1)
        b.lines[b.row].wrappedFromPrevious = softWrap
        b.lines[b.row].wrapPadding = 0
        b.lines[b.row].clearedPadding = false
    }

    private fun reverseIndex() {
        b.pendingWrap = false; if (b.row == top) scrollDown(1) else b.row = (b.row - 1).coerceAtLeast(0)
    }

    private fun move(row: Int, col: Int, relativeBounds: Boolean = false) {
        b.row =
        row.coerceIn(if (relativeBounds && origin) top else 0, if (relativeBounds && origin) bottom else rows - 1)
        b.col = col.coerceIn(0, columns - 1); b.pendingWrap = false
    }

    private fun save() {
        b.savedRow = b.row; b.savedCol = b.col; b.savedStyle = style; b.savedOrigin = origin; b.savedWrap =
        wrap; b.savedG0 = g0; b.savedG1 = g1; b.savedShift = shift; b.savedPendingWrap = b.pendingWrap
    }

    private fun restore() {
        origin = b.savedOrigin; wrap = b.savedWrap; style = b.savedStyle; g0 = b.savedG0; g1 = b.savedG1; shift =
        b.savedShift; move(b.savedRow, b.savedCol, true); b.pendingWrap =
        b.savedPendingWrap && b.col == columns - 1 && wrap
    }

    private fun switchAlt(on: Boolean, saveCursor: Boolean, clear: Boolean) {
        if (on == alt) return
        b.marginTop = top; b.marginBottom = bottom
        if (on) {
            if (saveCursor) save(); if (clear) alternate = fresh(); alt = true
        } else {
            alt = false; if (clear) alternate = fresh()
        }
        top = b.marginTop; bottom = b.marginBottom
        if (!on && saveCursor) restore()
        clusterOpen = false
    }

    private fun reset() {
        welcomeAfterClear = false
        clearHistory(); primary = fresh(); alternate = fresh(); alt = false; top = 0; bottom = rows - 1; style =
        AnsiStyle()
        origin = false; wrap = true; insert = false; newline = false; visible = true; applicationCursor =
        false; applicationKeypad = false
        mouseMode = 0; sgrMouse = false; bracketedPaste = false; focusReporting = false
        cursorStyle = 0; reverseVideo = false; backspaceSendsBs = false; clusterOpen = false
        g0 = false; g1 = false; shift = false; tabs = BooleanArray(columns) { it > 0 && it % 8 == 0 }
    }

    private fun cellWidth(cp: Int): Int {
        val type = Character.getType(cp)
        if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() || type == Character.FORMAT.toInt() || cp in 0x1f3fb..0x1f3ff) return 0
        return if (cp in 0x1100..0x115f || cp == 0x2329 || cp == 0x232a || cp in 0x2e80..0xa4cf && cp != 0x303f || cp in 0xac00..0xd7a3 || cp in 0xf900..0xfaff || cp in 0xfe10..0xfe19 || cp in 0xfe30..0xfe6f || cp in 0xff00..0xff60 || cp in 0xffe0..0xffe6 || cp in 0x1f1e6..0x1f1ff || cp in 0x1f300..0x1faff || cp in 0x20000..0x3fffd) 2 else 1
    }

    private fun put(cp: Int) {
        val glyph =
        if ((if (shift) g1 else g0) && cp in 0x60..0x7e) "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"[cp - 0x60].toString() else String(
            Character.toChars(cp)
        )
        var width = cellWidth(cp)
        val previousLine = b.lines[b.row]
        val previous = clusterColumn
        if (clusterOpen && previous in previousLine.indices) {
            val cell = previousLine[previous]
            val last = if (cell.text.isEmpty()) -1 else cell.text.codePointBefore(cell.text.length)
            val regionalPair = cp in 0x1f1e6..0x1f1ff &&
            last in 0x1f1e6..0x1f1ff && cell.text.codePointCount(0, cell.text.length) == 1
            if (width == 0 || last == 0x200d || regionalPair || cp == 0x20e3 ||
                Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt()
            ) {
                if (cell.text.length + glyph.length <= 64) {
                    val expand = cell.width == 1 && previous + 1 < columns &&
                    (cp == 0xfe0f || cp == 0x20e3 || width == 2)
                    if (expand) {
                        eraseCell(previousLine, previous + 1)
                        previousLine[previous] = cell.copy(text = cell.text + glyph, width = 2)
                        previousLine[previous + 1] = VtCell("", cell.style, 0)
                        b.col = (previous + 2).coerceAtMost(columns - 1)
                        b.pendingWrap = previous + 2 == columns && wrap
                    } else previousLine[previous] = cell.copy(text = cell.text + glyph)
                }
                return
            }
        }
        if (width == 0) return
        if (width > columns) width = 1
        if (b.pendingWrap || width == 2 && b.col == columns - 1 && wrap) {
            b.lines[b.row].wrapPadding = if (b.pendingWrap) 0 else 1
            b.col = 0; index(softWrap = true)
        }
        if (width == 2 && b.col == columns - 1) width = 1
        val line = b.lines[b.row]
        line.clearedPadding = false
        if (insert) {
            repeat(width) { line.add(b.col, VtCell(style = style)); line.removeAt(columns) }; repair(line)
        }
        eraseCell(line, b.col); if (width == 2) eraseCell(line, b.col + 1)
        line[b.col] = VtCell(glyph, style, width)
        clusterOpen = true; clusterColumn = b.col
        if (width == 2) line[b.col + 1] = VtCell("", style, 0)
        if (b.col + width >= columns) {
            b.col = columns - 1; b.pendingWrap = wrap
        } else b.col += width
    }

    private fun control(cp: Int) {
        when (cp) {
            8 -> move(b.row, b.col - 1)
            9 -> {
                var c = b.col + 1; while (c < columns - 1 && !tabs[c]) c++; move(b.row, c)
            }

            10, 11, 12 -> {
                if (newline) b.col = 0; index()
            }

            13 -> move(b.row, 0)
            14 -> shift = true
            15 -> shift = false
        }
    }

    @Synchronized
    fun append(chunk: String): List<String> {
        val responses = ArrayList<String>(); cached = null
        fun accept(cp: Int) {
            if (cp == 0x18 || cp == 0x1a) {
                mode = 0; seq.setLength(0); clusterOpen = false; return
            }
            if (mode == 3 || mode == 4) {
                mode = if ((cp == 7 && stringIsOsc) || cp == 0x9c || mode == 4 && cp == 92) 0
                else if (cp == 27) 4 else 3
                return
            }
            if (cp == 27) {
                mode = 1; seq.setLength(0); clusterOpen = false; return
            }
            if (cp < 32) {
                clusterOpen = false; control(cp); return
            }
            if (cp == 0x7f) return
            when (mode) {
                1 -> {
                    mode = 0; when (cp.toChar()) {
                        '[' -> {
                            mode = 2; seq.setLength(0)
                        }; ']', 'P', '_', '^', 'X' -> {
                            stringIsOsc = cp == ']'.code; mode = 3
                        }

                        '(', ')' -> {
                            charsetTarget = cp; mode = 5
                        }

                        '#', '%', '*', '+', ' ', '$' -> {
                            charsetTarget = cp; mode = 6
                        }

                        '7' -> save(); '8' -> restore(); 'D' -> index(); 'E' -> {
                            b.col = 0; index()
                        }; 'M' -> reverseIndex()
                        'H' -> tabs[b.col] = true; '=' -> applicationKeypad = true; '>' -> applicationKeypad = false
                        'c' -> reset(); 'Z' -> if (responses.size < 64) responses.add("\u001b[?1;2c")
                    }
                }

                2 -> {
                    when {
                        cp in 0x40..0x7e -> {
                            csi(cp.toChar(), seq.toString(), responses)
                            mode = 0
                            seq.setLength(0)
                        }

                        cp in 0x20..0x3f && seq.length < 256 -> seq.append(cp.toChar())

                        else -> {
                            mode = 7
                            seq.setLength(0)
                        }
                    }
                }

                5 -> {
                    if (charsetTarget == '('.code) g0 = cp == '0'.code else g1 = cp == '0'.code; mode = 0
                }

                6 -> {
                    if (charsetTarget == '#'.code && cp == '8'.code) {
                        for (row in b.lines) {
                            row.wrappedFromPrevious = false; row.wrapPadding = 0; row.clearedPadding = false
                            for (c in row.indices) row[c] = VtCell("E")
                        }
                        move(0, 0)
                    }; mode = 0
                }

                7 -> if (cp in 0x40..0x7e) mode = 0
                else -> when (cp) {
                    0x9b -> {
                        mode = 2; seq.setLength(0); clusterOpen = false
                    }

                    0x84 -> {
                        clusterOpen = false; index()
                    }

                    0x85 -> {
                        clusterOpen = false; b.col = 0; index()
                    }

                    0x88 -> tabs[b.col] = true
                    0x8d -> {
                        clusterOpen = false; reverseIndex()
                    }

                    0x90, 0x9d, 0x9e, 0x9f, 0x98 -> {
                        stringIsOsc = cp == 0x9d; mode = 3; clusterOpen = false
                    }; in 0x7f..0x9f -> Unit; else -> put(cp)
                }
            }
        }
        for (c in chunk) {
            val high = highSurrogate
            if (high != null) {
                highSurrogate = null; if (Character.isLowSurrogate(c)) {
                    accept(Character.toCodePoint(high, c)); continue
                } else accept(0xfffd)
            }
            if (Character.isHighSurrogate(c)) highSurrogate =
            c else accept(if (Character.isLowSurrogate(c)) 0xfffd else c.code)
        }
        return responses
    }

    private fun csi(final: Char, raw: String, replies: MutableList<String>) {
        fun reply(s: String) {
            if (replies.size < 64) replies.add(s)
        }
        if (final == 'q' && raw.endsWith(' ')) {
            val value = raw.dropLast(1).ifEmpty { "0" }.toIntOrNull()
            if (value != null && value in 0..6) cursorStyle = value
            return
        }
        if (final == 'p' && raw == "!") {
            style = AnsiStyle(); origin = false; wrap = true; insert = false; newline = false
            visible = true; applicationCursor = false; applicationKeypad = false
            top = 0; bottom = rows - 1; g0 = false; g1 = false; shift = false
            b.pendingWrap = false; b.savedRow = 0; b.savedCol = 0; b.savedStyle = style
            b.savedOrigin = false; b.savedWrap = true; b.savedG0 = false; b.savedG1 = false
            b.savedShift = false; b.savedPendingWrap = false
            return
        }
        if (final == 'p' && raw.endsWith('$')) {
            val privateMode = raw.startsWith('?')
            val number = raw.removePrefix("?").dropLast(1).toIntOrNull() ?: return
            val enabled = if (privateMode) when (number) {
                1 -> applicationCursor; 5 -> reverseVideo; 6 -> origin; 7 -> wrap; 25 -> visible
                9, 1000, 1002, 1003 -> mouseMode == number
                66 -> applicationKeypad; 67 -> backspaceSendsBs; 1004 -> focusReporting
                1006 -> sgrMouse; 47, 1047, 1049 -> alt; 2004 -> bracketedPaste
                else -> null
            } else when (number) {
                4 -> insert; 20 -> newline; else -> null
            }
            val prefix = if (privateMode) "?" else ""
            val state = when (enabled) {
                true -> 1; false -> 2; null -> 0
            }
            reply($$"\u001b[$$prefix$$number;$$state$y")
            return
        }
        if (final == 'c' && (raw == ">" || raw == ">0")) {
            reply("\u001b[>0;0;0c"); return
        }
        val decPrivate = raw.startsWith('?')
        val body = if (decPrivate) raw.drop(1) else raw
        if (final == 'm' && !decPrivate) {
            if (TerminalUpgradeFlags.ANSI_COLORS) style = AnsiColors.apply(style, body); return
        }
        if (body.any { it !in '0'..'9' && it != ';' }) return
        val values = body.split(';').map { it.toIntOrNull()?.coerceIn(0, 65535) ?: 0 }
        fun p(i: Int = 0, default: Int = 1) = values.getOrElse(i) { 0 }.let { if (it == 0) default else it }
        if (final == 'h' || final == 'l') {
            val on = final == 'h'
            for (v in values) if (decPrivate) when (v) {
                1 -> applicationCursor = on; 5 -> reverseVideo = on; 6 -> {
                    origin = on; move(if (on) top else 0, 0)
                }; 7 -> {
                    wrap = on; b.pendingWrap = false
                }; 25 -> visible = on
                9, 1000, 1002, 1003 -> if (TerminalUpgradeFlags.XTERM_INPUT) {
                    if (on) mouseMode = v else if (mouseMode == v) mouseMode = 0
                }

                66 -> applicationKeypad = on; 67 -> backspaceSendsBs = on
                1004 -> if (TerminalUpgradeFlags.XTERM_INPUT) focusReporting =
                on; 1006 -> if (TerminalUpgradeFlags.XTERM_INPUT) sgrMouse =
                on; 2004 -> if (TerminalUpgradeFlags.XTERM_INPUT) bracketedPaste = on
                47 -> switchAlt(on, saveCursor = false, clear = false)
                1047 -> switchAlt(
                    on,
                    saveCursor = false,
                    clear = !on
                )
                1048 -> if (on) save() else restore()
                1049 -> switchAlt(on, saveCursor = true, clear = true)
            } else when (v) {
                4 -> insert = on; 20 -> newline = on
            }
            return
        }
        if (decPrivate && final != 'n') return
        when (final) {
            'A' -> move(
                if (b.row >= top) (b.row - p()).coerceAtLeast(top) else b.row - p(),
                b.col,
                true
            ); 'B', 'e' -> move(if (b.row <= bottom) (b.row + p()).coerceAtMost(bottom) else b.row + p(), b.col, true)
            'C', 'a' -> move(b.row, b.col + p()); 'D' -> move(b.row, b.col - p())
            'E' -> move(b.row + p(), 0, true); 'F' -> move(b.row - p(), 0, true)
            'I', 'Z' -> {
                var c = b.col
                repeat(p().coerceAtMost(columns)) {
                    if (final == 'I') {
                        c = (c + 1).coerceAtMost(columns - 1); while (c < columns - 1 && !tabs[c]) c++
                    } else {
                        c = (c - 1).coerceAtLeast(0); while (c > 0 && !tabs[c]) c--
                    }
                }; move(b.row, c)
            }

            'G', '`' -> move(b.row, p() - 1); 'd' -> move((if (origin) top else 0) + p() - 1, b.col, true)
            'H', 'f' -> move((if (origin) top else 0) + p() - 1, p(1) - 1, true)
            'J' -> {
                b.pendingWrap = false; when (values[0]) {
                    0 -> {
                        erase(b.row, b.col, columns - 1); for (r in b.row + 1 until rows) erase(r, 0, columns - 1)
                    }; 1 -> {
                        for (r in 0 until b.row) erase(r, 0, columns - 1); erase(b.row, 0, b.col)
                    }; 2 -> for (r in 0 until rows) erase(r, 0, columns - 1); 3 -> if (!alt) {
                        welcomeAfterClear = false; clearHistory()
                    }
                }
            }

            'K' -> {
                b.pendingWrap = false; when (values[0]) {
                    0 -> erase(b.row, b.col, columns - 1); 1 -> erase(b.row, 0, b.col); 2 -> erase(
                        b.row,
                        0,
                        columns - 1
                    )
                }
            }

            'X' -> {
                erase(b.row, b.col, b.col + p() - 1); b.pendingWrap = false
            }

            '@', 'P' -> {
                val line = b.lines[b.row]; repeat(p().coerceAtMost(columns - b.col)) {
                    if (final == '@') {
                        line.add(b.col, VtCell(style = style)); line.removeAt(columns)
                    } else {
                        line.removeAt(b.col); line.add(VtCell(style = style))
                    }
                }; repair(line); b.pendingWrap = false
            }

            'L', 'M' -> if (b.row in top..bottom) {
                repeat(p().coerceAtMost(bottom - b.row + 1)) {
                    if (final == 'L') {
                        b.lines.removeAt(bottom); b.lines.add(b.row, blankLine(style))
                    } else {
                        b.lines.removeAt(b.row); b.lines.add(bottom, blankLine(style))
                    }
                }; b.pendingWrap = false
            }

            'S' -> scrollUp(p()); 'T' -> scrollDown(p())
            'r' -> {
                val t = p() - 1
                val end = p(1, rows) - 1; if (t in 0 until rows && end in t + 1 until rows) {
                    top = t; bottom = end; move(if (origin) top else 0, 0)
                }
            }

            's' -> save(); 'u' -> restore(); 'g' -> when (values[0]) {
                0 -> tabs[b.col] = false; 3 -> tabs.fill(false)
            }

            'n' -> when (values[0]) {
                5 -> if (!decPrivate) reply("\u001b[0n"); 6 -> reply("\u001b[${if (decPrivate) "?" else ""}${b.row - (if (origin) top else 0) + 1};${b.col + 1}R")
            }

            'c' -> if (values[0] == 0) reply("\u001b[?1;2c")
        }
    }
}
