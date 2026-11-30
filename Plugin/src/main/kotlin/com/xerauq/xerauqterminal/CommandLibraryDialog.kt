package com.xerauq.xerauqterminal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp


@Composable
internal fun CommandLibraryDialog(
    project: String,
    favoriteSeed: String?,
    onUse: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val initial = remember(project) { runCatching { CommandProductivityStore.profile(context, project) } }
    var profile by remember(project) { mutableStateOf(initial.getOrDefault(CommandProfile())) }
    var failure by remember(project) { mutableStateOf(initial.exceptionOrNull()?.message.orEmpty()) }
    var page by remember { mutableStateOf(SavedCommandKind.FAVORITE.label) }
    var editing by remember { mutableStateOf(favoriteSeed != null) }
    var kind by remember { mutableStateOf(SavedCommandKind.FAVORITE) }
    var original by remember { mutableStateOf<SavedCommand?>(null) }
    var name by remember { mutableStateOf("") }
    var body by remember { mutableStateOf(favoriteSeed.orEmpty()) }
    var pendingDelete by remember { mutableStateOf<SavedCommand?>(null) }
    var pendingClear by remember { mutableStateOf(false) }
    val ready = initial.isSuccess
    fun change(action: () -> CommandProfile): Boolean = try {
        profile = action(); failure = ""; true
    } catch (e: Exception) {
        failure = e.message ?: "Unable to save command settings."; false
    }

    fun startEdit(type: SavedCommandKind, item: SavedCommand? = null) {
        kind = type; original = item; name = item?.name.orEmpty(); body = item?.body.orEmpty(); failure = ""; editing =
            true
    }

    fun back() {
        when {
            pendingDelete != null -> pendingDelete = null
            pendingClear -> pendingClear = false
            editing -> {
                editing = false; failure = ""
            }

            else -> onClose()
        }
    }

    val delete = pendingDelete
    TerminalWindowDialog(
        onDismissRequest = { back() },
        stableKeyboardLayout = false,
        title = {
            Text(
                when {
                    delete != null -> "Remove saved command?"; pendingClear -> "Clear saved history?"; editing -> if (original == null) "New ${kind.name.lowercase()}" else "Edit ${kind.name.lowercase()}"; else -> "Command library"
                }, fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            key(page, editing, delete, pendingClear) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    when {
                        delete != null -> Text("Remove '${delete.name}' from this project? This does not run any command.")
                        pendingClear -> Text("Clear only the saved command history for this project? Commands still held by an open shell remain in its live history.")
                        editing -> {
                            Text(
                                when (kind) {
                                    SavedCommandKind.FAVORITE -> "Save a command for reuse. Selecting it fills the input; Run executes it."
                                    SavedCommandKind.ALIAS -> "Enter a shortcut such as ll for ls -la. At a recognized local shell prompt, the first word is expanded once, preserving its arguments. Existing terminal commands cannot be replaced."
                                    SavedCommandKind.MACRO -> "Enter one complete command per line (up to 20). Invoke @name at a recognized local shell prompt. Each step runs in the same shell, and the next runs only if the previous succeeds."
                                }, style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedTextField(
                                value = name,
                                onValueChange = { if (it.length <= CommandProductivity.MAX_NAME) name = it },
                                label = { Text("Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = body,
                                onValueChange = { if (it.length <= CommandProductivity.MAX_COMMAND) body = it },
                                label = { Text(if (kind == SavedCommandKind.MACRO) "Commands (one per line)" else "Command") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = kind != SavedCommandKind.MACRO,
                                minLines = if (kind == SavedCommandKind.MACRO) 4 else 1,
                                maxLines = if (kind == SavedCommandKind.MACRO) 8 else 1
                            )
                            Text(
                                "Do not save passwords, tokens or pairing codes. Saved commands are stored privately on this device, not encrypted by the plugin.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        else -> {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                (SavedCommandKind.entries.map { it.label } + "History").forEach { label ->
                                    if (page == label) FilledTonalButton(
                                        onClick = { page = label },
                                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp)
                                    ) { Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                                    else TextButton(
                                        onClick = { page = label },
                                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp)
                                    ) { Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                            if (page == "History") {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Persistent history", fontWeight = FontWeight.Medium)
                                        Text(
                                            "Save up to 200 commands per project across restarts.",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    Switch(
                                        checked = profile.historyEnabled,
                                        enabled = ready,
                                        onCheckedChange = { enabled ->
                                            change {
                                                CommandProductivityStore.setHistory(
                                                    context,
                                                    project,
                                                    enabled
                                                )
                                            }
                                        })
                                }
                                Text(
                                    "Only recognized local shell prompts are persisted. A leading space or Private input skips history. Sensitive-command filtering is best effort; disable persistence if entering secrets. Turning it off retains existing saved entries until cleared.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(
                                    onClick = { pendingClear = true },
                                    enabled = ready && profile.history.isNotEmpty()
                                ) { Text("Clear saved history") }
                                if (profile.history.isEmpty()) Text(
                                    "No saved commands.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                profile.history.asReversed().forEach { command ->
                                    HorizontalDivider()
                                    TextButton(onClick = { onUse(command) }, modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            command,
                                            fontFamily = FontFamily.Monospace,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            } else {
                                val type = SavedCommandKind.entries.first { it.label == page }
                                TextButton(
                                    onClick = { startEdit(type) },
                                    enabled = ready
                                ) { Text("+ New ${type.name.lowercase()}") }
                                val entries = profile.entries.filter { it.kind == type }
                                if (entries.isEmpty()) Text(
                                    "No ${page.lowercase()} yet.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                entries.forEach { item ->
                                    HorizontalDivider()
                                    Text(item.name, fontWeight = FontWeight.Medium)
                                    Text(
                                        item.body,
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { onUse(CommandProductivity.invocation(item)) }) { Text("Use") }
                                        TextButton(onClick = { startEdit(type, item) }) { Text("Edit") }
                                        TextButton(onClick = { pendingDelete = item }) { Text("Remove") }
                                    }
                                }
                            }
                        }
                    }
                    if (failure.isNotBlank()) Text(
                        failure,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            when {
                delete != null -> TextButton(onClick = {
                    if (change {
                            CommandProductivityStore.remove(
                                context,
                                project,
                                delete
                            )
                        }) pendingDelete = null
                }, enabled = ready) { Text("Remove") }

                pendingClear -> TextButton(onClick = {
                    if (change {
                            CommandProductivityStore.clearHistory(
                                context,
                                project
                            )
                        }) pendingClear = false
                }, enabled = ready) { Text("Clear") }

                editing -> TextButton(onClick = {
                    if (change {
                            CommandProductivityStore.save(
                                context,
                                project,
                                SavedCommand(kind, name, body),
                                original
                            )
                        }) editing = false
                }, enabled = ready) { Text("Save") }

                else -> TextButton(onClick = onClose) { Text("Close") }
            }
        },
        dismissButton = if (editing || pendingClear || delete != null) {
            { TextButton(onClick = { back() }) { Text("Cancel") } }
        } else null
    )
}
