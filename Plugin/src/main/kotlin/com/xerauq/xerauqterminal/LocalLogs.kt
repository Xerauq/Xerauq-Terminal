package com.xerauq.xerauqterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun copyText(context: Context, label: String, value: String) {
    val clipboard =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: error("Clipboard unavailable")
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
}

@Composable
internal fun LocalLogsDialog(project: String, appearance: TerminalAppearance, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var buffer by remember { mutableStateOf("crash") }
    var level by remember { mutableStateOf("V") }
    var pid by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var capture by remember { mutableStateOf<LogCapture?>(null) }
    var status by remember { mutableStateOf("Ready") }
    var message by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var bytes by remember { mutableStateOf(0L) }
    var exporting by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(true) }
    val scroll = rememberScrollState()
    val shown = remember(output, query) {
        if (query.isBlank()) output else output.lineSequence().filter { it.contains(query, ignoreCase = true) }
            .joinToString("\n")
    }
    DisposableEffect(Unit) { onDispose { capture?.close() } }
    LaunchedEffect(capture) {
        val current = capture ?: return@LaunchedEffect
        while (true) {
            output = current.snapshot(); running = current.running; status = current.status; bytes = current.size
            if (!running) {
                output = current.snapshot(); bytes = current.size; break
            }
            delay(250)
        }
    }
    var rawView by remember(appearance.simpleTerminal) { mutableStateOf(false) }
    val simple = appearance.simpleTerminal && !rawView
    val palette = remember(appearance.theme, appearance.accentOverride, appearance.highContrastConsole) {
        terminalPalette(appearance)
    }
    val displayed = rememberSimpleTerminalText(shown, simple, palette, logMode = true)
    LaunchedEffect(displayed, follow) { if (follow) scroll.scrollTo(scroll.maxValue) }
    fun start(live: Boolean) {
        if (running || exporting) return
        try {
            val args = localLogArgs(buffer, level, pid, live)
            val home = TerminalHost.registration?.privateDataDir?.toFile() ?: error("Terminal engine unavailable")
            val file = File.createTempFile("logcat-", ".txt", home.apply { mkdirs() })
            capture?.close(); output = ""; bytes = 0; message = ""; status = "Starting"; running = true
            capture = LogCapture(file, args).also { it.start() }
        } catch (e: Exception) {
            message = e.message ?: "Unable to start capture"
        }
    }
    TerminalWindowDialog(onDismissRequest = { if (!exporting) onClose() }, title = { Text("Local Logcat") }, text = {
        Column(Modifier.heightIn(max = 570.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "CodeAssist-visible logs only. No ADB pairing required. Export includes the entire captured stream (up to 16 MiB).",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LogChoice("Buffer", buffer, listOf("crash", "main", "system", "all"), !running) { buffer = it }
                LogChoice("Level", level, listOf("V", "D", "I", "W", "E", "F"), !running) { level = it }
            }
            OutlinedTextField(
                pid,
                { pid = it.filter(Char::isDigit).take(10) },
                label = { Text("PID (optional)") },
                enabled = !running,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                query,
                { query = it },
                label = { Text("Filter text / package / tag") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                TextButton(onClick = { start(false) }, enabled = !running && !exporting) { Text("Dump") }
                TextButton(onClick = { start(true) }, enabled = !running && !exporting) { Text("Live") }
                TextButton(onClick = { capture?.stop() }, enabled = running) { Text("Stop") }
                TextButton(onClick = { follow = !follow }) { Text(if (follow) "Follow ✓" else "Follow") }
            }
            Text("$status • $bytes bytes • display: recent text", style = MaterialTheme.typography.bodySmall)
            if (appearance.simpleTerminal) {
                TerminalAction(if (rawView) "Show explanations" else "Show original output", { rawView = !rawView })
            }
            SelectionContainer(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)) {
                if (shown.isBlank()) Text("No matching log lines.", fontSize = 11.sp)
                else Text(
                    displayed,
                    fontFamily = if (simple) FontFamily.Default else FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    runCatching {
                        copyText(context, "Logcat visible text", shown); message = "Visible text copied."
                    }.onFailure { message = it.message.orEmpty() }
                }, enabled = shown.isNotBlank()) { Text("Copy view") }
                TextButton(onClick = {
                    val current = capture ?: return@TextButton
                    exporting = true
                    scope.launch {
                        try {
                            message = withContext(Dispatchers.IO) { "Saved: ${current.export(project).absolutePath}" }
                        } catch (e: Exception) {
                            message = "Export failed: ${e.message}"
                        } finally {
                            exporting = false
                        }
                    }
                }, enabled = capture != null && !exporting && bytes > 0) { Text("Export all") }
            }
            if (message.isNotBlank()) SelectionContainer { Text(message, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = { TextButton(onClick = onClose, enabled = !exporting) { Text("Close") } })
}

@Composable
private fun LogChoice(
    label: String,
    value: String,
    choices: List<String>,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled) { Text("$label: $value ▾") }
        TerminalDropdownMenu(open, { open = false }) {
            choices.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item) },
                    onClick = { onSelect(item); open = false })
            }
        }
    }
}
