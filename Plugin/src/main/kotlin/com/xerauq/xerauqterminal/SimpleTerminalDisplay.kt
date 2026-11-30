package com.xerauq.xerauqterminal

import androidx.compose.runtime.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext


@Composable
internal fun rememberSimpleTerminalText(
    output: String,
    enabled: Boolean,
    palette: TerminalPalette,
    logMode: Boolean = false,
    onInspect: () -> Unit = {}
): AnnotatedString {
    val latest by rememberUpdatedState(output)
    val inspect by rememberUpdatedState(onInspect)
    var selection by remember(enabled, logMode) { mutableStateOf(SimpleTerminal.EchoSelection()) }
    val report by produceState<Pair<String, AnnotatedString>?>(null, enabled, palette, logMode) {
        value = null
        if (enabled) {
            var analyzedSource: String? = null
            var blocks = emptyList<SimpleTerminal.Block>()
            snapshotFlow { latest to selection }.collect { (source, selected) ->
                val expanded = selected.forOutput(source)
                if (expanded.isEmpty() && selected.offsets.isNotEmpty() && selection == selected) {
                    selection = SimpleTerminal.EchoSelection()
                }
                val annotated = withContext(Dispatchers.Default) {
                    if (analyzedSource != source) {
                        blocks = SimpleTerminal.explain(source, logMode)
                        analyzedSource = source
                    }
                    buildAnnotatedString {
                        var rawOffset = 0
                        for ((note, raw, displayRaw, detailsToggle) in blocks) {
                            val offset = rawOffset
                            rawOffset += raw.length
                            if (note.title.isNotEmpty()) {
                                if (length > 0) append('\n')
                                withStyle(SpanStyle(color = palette.accent, fontWeight = FontWeight.SemiBold)) {
                                    append(note.title)
                                }
                                append('\n')
                                withStyle(SpanStyle(color = palette.text)) { append(note.detail) }
                                append('\n')
                            }
                            withStyle(SpanStyle(color = palette.muted, fontFamily = FontFamily.Monospace)) {
                                if (detailsToggle) {
                                    val isExpanded = offset in expanded
                                    withLink(
                                        LinkAnnotation.Clickable(
                                            tag = "log-details-$offset",
                                            styles = TextLinkStyles(
                                                style = SpanStyle(
                                                    color = palette.accent,
                                                    textDecoration = TextDecoration.Underline
                                                )
                                            ),
                                            linkInteractionListener = {
                                                val next = selection.toggle(latest, source, offset, raw)
                                                if (next != selection) {
                                                    inspect()
                                                    selection = next
                                                }
                                            }
                                        )) {
                                        append(
                                            if (isExpanded) "Hide original crash log" else displayRaw.trimEnd(
                                                '\r',
                                                '\n'
                                            )
                                        )
                                    }
                                    append('\n')
                                    if (isExpanded) append(raw)
                                } else if (displayRaw == raw) {
                                    append(raw)
                                } else {
                                    val text = if (offset in expanded) raw else displayRaw
                                    val visible = text.trimEnd('\r', '\n')
                                    withLink(
                                        LinkAnnotation.Clickable(
                                            tag = "shell-echo-$offset",
                                            styles = TextLinkStyles(
                                                style = SpanStyle(
                                                    color = palette.accent,
                                                    textDecoration = TextDecoration.Underline
                                                )
                                            ),
                                            linkInteractionListener = {
                                                val next = selection.toggle(latest, source, offset, raw)
                                                if (next != selection) {
                                                    inspect()
                                                    selection = next
                                                }
                                            }
                                        )) { append(visible) }
                                    append(text.substring(visible.length))
                                }
                            }
                        }
                    }
                }
                value = source to annotated
            }
        }
    }
    if (!enabled) return remember(output) { AnnotatedString(output) }
    val completed = report
    if (completed != null && completed.first == output) return completed.second
    return remember(output, completed) {
        buildAnnotatedString {
            if (completed != null && completed.first.isNotEmpty() && output.startsWith(completed.first)) {
                append(completed.second)
                if (output.length > completed.first.length) {
                    append("\nPreparing explanations for new output…\n")
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(output.substring(completed.first.length)) }
                }
            } else if (output.isNotEmpty()) {
                append("Preparing explanations…\n")
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(output) }
            }
        }
    }
}
