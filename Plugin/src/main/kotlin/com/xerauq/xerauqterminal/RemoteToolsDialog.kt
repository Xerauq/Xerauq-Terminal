package com.xerauq.xerauqterminal

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteToolForm(content: @Composable ColumnScope.() -> Unit) {
    val footer = LocalRemoteFooterSpace.current
    val footerPixels = with(LocalDensity.current) { footer.toPx() }
    val original = LocalBringIntoViewSpec.current
    val adjusted = remember(original, footerPixels) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
            original.calculateScrollDistance(offset, size, (containerSize - footerPixels).coerceAtLeast(1f))
        }
    }
    val scroll = rememberScrollState()
    CompositionLocalProvider(LocalBringIntoViewSpec provides adjusted) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 460.dp + footer).verticalScroll(scroll).padding(bottom = footer),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val columnScope = this
            CompositionLocalProvider(LocalBringIntoViewSpec provides original) { columnScope.content() }
        }
    }
}

@Composable
internal fun RemoteProfilesDialog(onClose: () -> Unit, onSelect: (RemoteSeed) -> Unit) {
    var items by remember { mutableStateOf(emptyList<Pair<String, RemoteSeed>>()) }
    var message by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<String?>(null) }
    fun reload() {
        runCatching { RemoteTools.profiles(TerminalHost.remotePrivateDir()) }.onSuccess { items = it }
        .onFailure { message = it.message.orEmpty() }
    }
    LaunchedEffect(Unit) { reload() }
    TerminalWindowDialog(onDismissRequest = onClose, title = { Text("Saved SSH/SFTP profiles") }, text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "Save a profile from a connection form. Passwords and key passphrases are never saved. Verify the stored fingerprint before connecting.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (items.isEmpty()) Text("No saved profiles.")
                items.forEach { (label, seed) ->
                    Text(label, style = MaterialTheme.typography.titleSmall)
                    Text("${seed.user}@${seed.host}:${seed.port}", style = MaterialTheme.typography.bodySmall)
                    Text(seed.fingerprint, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { onSelect(seed.copy(sftp = false)) }) { Text("SSH") }
                        TextButton(onClick = { onSelect(seed.copy(sftp = true)) }) { Text("SFTP") }
                        TextButton(onClick = { pendingDelete = label }) { Text("Delete") }
                    }
                    if (pendingDelete == label) {
                        Text("Delete this saved profile? Keys and active connections are unaffected.")
                        Row {
                            TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }; TextButton(onClick = {
                                    runCatching {
                                        RemoteTools.deleteProfile(
                                            TerminalHost.remotePrivateDir(),
                                            label
                                        )
                                    }.onFailure { message = it.message.orEmpty() }
                                    pendingDelete = null; reload()
                            }) { Text("Confirm delete") }
                        }
                    }
                    HorizontalDivider()
                }
                if (message.isNotEmpty()) Text(message)
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}

@Composable
internal fun RemoteKeyDialog(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    var label by remember { mutableStateOf("") }
    val secret = remember { TextFieldState() }
    val confirm = remember { TextFieldState() }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var keys by remember { mutableStateOf(emptyList<RemoteTools.Generated>()) }
    fun clear() {
        secret.edit { replace(0, length, "") }; confirm.edit { replace(0, length, "") }; show = false
    }

    fun close() {
        if (!busy) {
            clear(); onClose()
        }
    }
    LaunchedEffect(Unit) {
        runCatching { RemoteTools.keys(TerminalHost.remotePrivateDir()) }.onSuccess { keys = it }
        .onFailure { message = it.message.orEmpty() }
    }
    TerminalWindowDialog(
        onDismissRequest = { close() },
        stableKeyboardLayout = true,
        properties = DialogProperties(
            securePolicy = if (show) {
                SecureFlagPolicy.SecureOn
            } else {
                SecureFlagPolicy.Inherit
            }
        ),
        title = { Text("SSH key generator") },
        text = {
            RemoteToolForm {
                Text(
                    "Generate an encrypted Ed25519 OpenSSH key in private plugin storage. Copy only the public key to your server's authorized_keys. Never share the private key.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    label,
                    { label = it },
                    label = { Text("Key name") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedSecureTextField(
                    state = secret,
                    label = { Text("Passphrase") },
                    enabled = !busy,
                    textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedSecureTextField(
                    state = confirm,
                    label = { Text("Confirm passphrase") },
                    enabled = !busy,
                    textObfuscationMode = if (show) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = { show = !show },
                    enabled = !busy
                ) { Text(if (show) "Hide passphrases" else "Show passphrases") }
                TextButton(
                    enabled = !busy && label.isNotBlank() && secret.text.isNotEmpty() && secret.text.toString() == confirm.text.toString(),
                    onClick = {
                        val bytes = secret.text.toString().toByteArray(Charsets.UTF_8)
                        val name = label.trim(); clear(); busy = true
                        scope.launch {
                            try {
                                val generated = withContext(Dispatchers.IO) {
                                    RemoteTools.generate(
                                        TerminalHost.remotePrivateDir(),
                                        name,
                                        bytes
                                    )
                                }
                                keys = listOf(generated) + keys; label = ""; message =
                                "Encrypted key generated and verified."
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = e.message ?: "Key generation failed."
                            } finally {
                                bytes.fill(0); busy = false
                            }
                        }
                }) { Text(if (busy) "Generating…" else "Generate encrypted key") }
                if (message.isNotEmpty()) Text(message)
                keys.forEach { item ->
                    HorizontalDivider(); Text(
                        item.path.substringBeforeLast('/').substringAfterLast('/'),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(item.fingerprint, style = MaterialTheme.typography.bodySmall)
                    Text(item.path, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(
                                        ClipData.newPlainText(
                                            "SSH public key",
                                            item.publicKey
                                        )
                                    )
                                )
                            }
                    }) { Text("Copy public key") }
                    TextButton(onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(
                                        ClipData.newPlainText(
                                            "Private key path",
                                            item.path
                                        )
                                    )
                                )
                            }
                    }) { Text("Copy private key path") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { close() }) { Text("Close") } })
}

@Composable
internal fun RemoteForwardDialog(shell: ShellSession, onClose: () -> Unit) {
    var remote by remember { mutableStateOf(false) }
    var listen by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("127.0.0.1") }
    var port by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var forwards by remember { mutableStateOf(emptyList<RemoteForward>()) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(shell) { forwards = withContext(Dispatchers.IO) { shell.forwardingList() } }
    fun operate(block: () -> Unit) {
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }; message = "Forwarding updated."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "Forwarding failed."
            } finally {
                try {
                    forwards = withContext(Dispatchers.IO) { shell.forwardingList() }
                } finally {
                    busy = false
                }
            }
        }
    }
    TerminalWindowDialog(
        onDismissRequest = { if (!busy) onClose() },
        stableKeyboardLayout = true,
        title = { Text("SSH port forwarding") },
        text = {
            RemoteToolForm {
                Text(
                    "Forwarding belongs to this SSH tab and ends when it disconnects. Listeners request loopback only. The remote server may override loopback binding; verify its GatewayPorts policy before forwarding.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row {
                    if (!remote) FilledTonalButton(onClick = {}) { Text("Local") } else TextButton(
                        onClick = {
                            remote = false
                        },
                        enabled = !busy
                    ) { Text("Local") }; if (remote) FilledTonalButton(onClick = {}) { Text("Remote") } else TextButton(
                        onClick = { remote = true },
                        enabled = !busy
                    ) { Text("Remote") }
                }
                Text(
                    if (remote) "Server loopback → destination reachable from this phone" else "Phone loopback → destination reachable from server",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    listen,
                    { listen = it },
                    label = { Text("Listening port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    target,
                    { target = it },
                    label = { Text("Destination host") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    port,
                    { port = it },
                    label = { Text("Destination port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(enabled = !busy && listen.toIntOrNull()?.let { it in 1..65535 } == true && port.toIntOrNull()
                    ?.let { it in 1..65535 } == true && target.isNotBlank(), onClick = {
                        val spec = RemoteForward(remote, listen.toInt(), target.trim(), port.toInt()); operate {
                            shell.addForward(
                                spec
                            )
                        }
                }) { Text("Add forward") }
                if (message.isNotEmpty()) Text(message)
                forwards.forEach { spec ->
                    HorizontalDivider(); Text(spec.toString()); TextButton(
                        enabled = !busy,
                        onClick = { operate { shell.removeForward(spec) } }) { Text("Remove forward") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Close") } })
}
