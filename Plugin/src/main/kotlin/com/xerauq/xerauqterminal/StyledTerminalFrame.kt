package com.xerauq.xerauqterminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

internal fun styledTerminalFrame(frame: TerminalFrame, palette: TerminalPalette): AnnotatedString =
    buildAnnotatedString {
        append(frame.text)
        for ((start, end, style) in frame.runs) {
            fun color(rgb: Int?): Color = rgb?.let { Color(it or 0xff000000.toInt()) } ?: Color.Unspecified
            val fg = color(style.foreground)
            val bg = color(style.background)
            addStyle(
                SpanStyle(
                    color = if (style.inverse) (if (bg == Color.Unspecified) palette.console else bg) else fg,
                    background = if (style.inverse) (if (fg == Color.Unspecified) palette.text else fg) else bg,
                    fontWeight = if (style.bold) FontWeight.Bold else null,
                    fontStyle = if (style.italic) FontStyle.Italic else null,
                    textDecoration = if (style.underline) TextDecoration.Underline else null
                ), start, end
            )
        }
    }
