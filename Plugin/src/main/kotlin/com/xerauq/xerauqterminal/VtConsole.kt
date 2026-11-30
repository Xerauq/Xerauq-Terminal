package com.xerauq.xerauqterminal

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb


@Composable
internal fun VtConsole(
    frame: VtFrame, palette: TerminalPalette, fontPx: Float, cellPx: Float,
    linePx: Float, modifier: Modifier = Modifier,
    onMouse: ((Int, Int, Int, Boolean, Boolean, Int) -> Unit)? = null
) {
    val normal = remember { Typeface.MONOSPACE }
    val bold = remember { Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    val italic = remember { Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC) }
    val boldItalic = remember { Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC) }
    val paint = remember(fontPx) { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = fontPx; typeface = normal } }
    var cursorPhase by remember { mutableStateOf(true) }
    LaunchedEffect(frame.cursorStyle, frame.cursorVisible, frame.cursorColumn, frame.cursorRow) {
        cursorPhase = true
        if (frame.cursorVisible && frame.cursorStyle in listOf(1, 3, 5)) {
            while (true) {
                delay(500.milliseconds)
                cursorPhase = !cursorPhase
            }
        }
    }
    val latestFrame by rememberUpdatedState(frame)
    val latestMouse by rememberUpdatedState(onMouse)
    @Suppress("SimplifyBooleanWithConstants")
    val mouseModifier = if (TerminalUpgradeFlags.XTERM_INPUT && onMouse != null && frame.mouseMode != 0)
        Modifier.pointerInput(frame.mouseMode, frame.sgrMouse, cellPx, linePx) {
            awaitPointerEventScope {
                var pressed = -1
                var lastColumn = -1
                var lastRow = -1
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull() ?: continue
                    val live = latestFrame
                    val column =
                        (change.position.x / cellPx.coerceAtLeast(1f)).toInt().plus(1).coerceIn(1, live.columns)
                    val row = (change.position.y / linePx.coerceAtLeast(1f)).toInt().plus(1).coerceIn(1, live.rows)
                    val mods = (if (event.keyboardModifiers.isShiftPressed) 4 else 0) or
                            (if (event.keyboardModifiers.isAltPressed) 8 else 0) or (if (event.keyboardModifiers.isCtrlPressed) 16 else 0)
                    when (event.type) {
                        PointerEventType.Press -> if (pressed < 0) {
                            pressed = when {
                                event.buttons.isSecondaryPressed -> 2; event.buttons.isTertiaryPressed -> 1; else -> 0
                            }
                            latestMouse?.invoke(pressed, column, row, false, false, mods)
                            lastColumn = column; lastRow = row; change.consume()
                        }

                        PointerEventType.Release -> if (pressed >= 0) {
                            latestMouse?.invoke(pressed, column, row, true, false, mods)
                            pressed = -1; change.consume()
                        }

                        PointerEventType.Move -> if (column != lastColumn || row != lastRow) {
                            if (live.mouseMode == 1003 || (live.mouseMode == 1002 && pressed >= 0)) {
                                latestMouse?.invoke(if (pressed >= 0) pressed else 3, column, row, false, true, mods)
                                change.consume()
                            }
                            lastColumn = column; lastRow = row
                        }

                        PointerEventType.Scroll -> {
                            val delta = change.scrollDelta
                            if (delta.y != 0f) latestMouse?.invoke(
                                if (delta.y < 0f) 64 else 65,
                                column,
                                row,
                                false,
                                false,
                                mods
                            )
                            if (delta.x != 0f) latestMouse?.invoke(
                                if (delta.x < 0f) 66 else 67,
                                column,
                                row,
                                false,
                                false,
                                mods
                            )
                            change.consume()
                        }

                        else -> Unit
                    }
                }
            }
        } else Modifier
    Canvas(modifier.then(mouseModifier)) {
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val defaultFg = palette.text.toArgb()
            val defaultBg = palette.console.toArgb()
            fun inverted(st: AnsiStyle) = st.inverse xor frame.reverseVideo
            fun rgb(value: Int?, default: Int) = value?.or(0xff000000.toInt()) ?: default
            val cw = cellPx.coerceAtLeast(1f)
            val lh = linePx.coerceAtLeast(1f)
            val save = native.save()
            native.clipRect(0f, 0f, size.width, size.height)
            try {
                for ((r, line) in frame.lines.withIndex()) {
                    val y = r * lh; if (y >= size.height) break
                    for ((c, cell) in line.withIndex()) {
                        val x = c * cw; if (x >= size.width) break
                        val st = cell.style
                        val bg = if (inverted(st)) rgb(st.foreground, defaultFg) else rgb(st.background, defaultBg)
                        if (bg != defaultBg) {
                            paint.style = Paint.Style.FILL; paint.color = bg; native.drawRect(
                                x,
                                y,
                                x + cw,
                                y + lh,
                                paint
                            )
                        }
                    }
                }
                for ((r, line) in frame.lines.withIndex()) {
                    val y = r * lh; if (y >= size.height) break
                    for ((c, cell) in line.withIndex()) {
                        val x = c * cw; if (x >= size.width) break
                        if (cell.width == 0) continue
                        val st = cell.style
                        paint.style = Paint.Style.FILL
                        paint.color = if (inverted(st)) rgb(st.background, defaultBg) else rgb(st.foreground, defaultFg)
                        paint.typeface = when {
                            st.bold && st.italic -> boldItalic; st.bold -> bold; st.italic -> italic; else -> normal
                        }
                        paint.isUnderlineText = st.underline
                        val metrics = paint.fontMetrics
                        val baseline = y + (lh - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent
                        val clip = native.save()
                        native.clipRect(x, y, x + cw * cell.width, y + lh)
                        native.drawText(cell.text, x, baseline, paint)
                        native.restoreToCount(clip)
                    }
                }
                if (frame.cursorVisible && cursorPhase) {
                    val x = frame.cursorColumn * cw
                    val y = frame.cursorRow * lh
                    paint.isUnderlineText = false; paint.color = palette.accent.toArgb()
                    when (frame.cursorStyle) {
                        3, 4 -> {
                            paint.style = Paint.Style.FILL; native.drawRect(x, y + lh - 2f, x + cw, y + lh, paint)
                        }

                        5, 6 -> {
                            paint.style = Paint.Style.FILL; native.drawRect(x, y, x + 2f, y + lh, paint)
                        }

                        1, 2 -> {
                            paint.style = Paint.Style.FILL
                            paint.alpha = 100; native.drawRect(x, y, x + cw, y + lh, paint); paint.alpha = 255
                        }

                        else -> {
                            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
                            native.drawRect(x + .5f, y + .5f, x + cw - .5f, y + lh - .5f, paint)
                        }
                    }
                    paint.style = Paint.Style.FILL
                }
            } finally {
                native.restoreToCount(save)
            }
        }
    }
}
