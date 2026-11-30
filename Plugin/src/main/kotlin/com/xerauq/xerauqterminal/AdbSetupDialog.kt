package com.xerauq.xerauqterminal

import android.content.Intent
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PairInput(val endpoint: String = "", val code: String = "")

internal fun validEndpoint(s: String): Boolean {
    val value = s.trim();
    val i = value.lastIndexOf(':')
    if (i <= 0 || value.any { it.isWhitespace() }) return false
    return value.substring(i + 1).toIntOrNull()?.let { it in 1..65535 } == true
}

@Composable
internal fun AdbSetupDialog(seed: PairInput, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var services by remember { mutableStateOf(emptyList<AdbService>()) }
    var discoveryStatus by remember { mutableStateOf("Searching…") }
    var refresh by remember { mutableStateOf(0) }
    var pairAddress by remember { mutableStateOf(seed.endpoint) }
    var code by remember { mutableStateOf(seed.code) }
    var connectAddress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var persistentMode by remember { mutableStateOf(false) }
    var modeKnown by remember { mutableStateOf(false) }
    var connectionStatus by remember { mutableStateOf("Checking saved connection…") }
    var verifiedEndpoint by remember { mutableStateOf<String?>(null) }
    var diagnostics by remember { mutableStateOf("") }
    var cancel by remember { mutableStateOf<Cancellation?>(null) }
    var notification by remember { mutableStateOf<AdbPairNotification?>(null) }

    DisposableEffect(context, refresh, busy) {
        AdbAutomation.attach(context)
        if (busy) {
            onDispose {}
        } else {
            services = emptyList()
            val discovery = AdbDiscovery(context) { list, text -> services = list; discoveryStatus = text }
            discovery.start()
            onDispose { discovery.close() }
        }
    }

    var automaticPair by remember { mutableStateOf(seed.endpoint.isBlank()) }
    var automaticConnect by remember { mutableStateOf(true) }
    LaunchedEffect(services, busy) {
        if (!busy) {
            val local = withContext(Dispatchers.IO) { AdbAutomation.localAddresses() }
            val own = services.filter { it.host.substringBefore('%') in local }
            if (automaticPair) pairAddress =
                own.filter { it.kind == "Pair" }.distinctBy { it.address }.singleOrNull()?.address.orEmpty()
            if (automaticConnect) connectAddress =
                verifiedEndpoint ?: own.filter { it.kind == "Connect" }.distinctBy { it.address }
                    .singleOrNull()?.address.orEmpty()
        }
    }
    val latestCancel by rememberUpdatedState(cancel)
    val latestNotification by rememberUpdatedState(notification)
    DisposableEffect(Unit) { onDispose { latestCancel?.cancel(); latestNotification?.close() } }

    suspend fun refreshConnection(stop: Cancellation) {
        connectionStatus = "Checking saved connection…"
        val mode = withContext(Dispatchers.IO) {
            val output = StringBuilder()
            runCatching {
                val exit =
                    TerminalHost.getBridge().runAdb(listOf("connection-mode"), ToolOutput { output.append(it) }, stop)
                check(exit == 0)
                when (output.toString().trim()) {
                    "persistent" -> true; "on-demand" -> false; else -> error("Unknown connection mode")
                }
            }.getOrNull()
        }
        if (mode != null) {
            persistentMode = mode; modeKnown = true
        } else modeKnown = false
        val report = withContext(Dispatchers.IO) {
            val output = StringBuilder()
            runCatching {
                val exit = TerminalHost.getBridge().runAdb(listOf("devices"), ToolOutput { output.append(it) }, stop)
                check(exit == 0) { "Device check failed ($exit)." }
                parseAdbConnectionStatus(output.toString())
            }.getOrElse {
                AdbConnectionStatus(
                    null,
                    "Connection check failed: ${it.message ?: it.javaClass.simpleName}"
                )
            }
        }
        if (stop.cancelled) {
            connectionStatus = "Connection check cancelled."
            return
        }
        verifiedEndpoint = report.endpoint
        connectionStatus = report.label
        if (automaticConnect && report.endpoint != null) connectAddress = report.endpoint
    }

    LaunchedEffect(Unit) {
        AdbAutomation.attach(context)
        val stop = Cancellation(); cancel = stop
        try {
            refreshConnection(stop)
        } finally {
            stop.cancel(); busy = false; cancel = null
        }
    }
    fun showBridgeDiagnostics() {
        scope.launch {
            diagnostics = withContext(Dispatchers.IO) {
                val host = TerminalHost.bridgeDiagnostics()
                val installed = runCatching {
                    val info = context.packageManager.getApplicationInfo("com.xerauq.xerauqterminal", 0)
                    val file = java.io.File(info.nativeLibraryDir, "libterminal.so")
                    "Installed APK: ${info.sourceDir}\nInstalled native directory: ${info.nativeLibraryDir}\nInstalled helper file: ${file.isFile}; executable: ${file.canExecute()}"
                }.getOrElse { "Installed package lookup: ${it.javaClass.simpleName}: ${it.message}" }
                "$host\n$installed"
            }
        }
    }

    fun perform(args: List<String>) {
        if (busy) return
        notification?.close(); notification = null
        busy = true; result = "Working…"; if (args.firstOrNull() != "connection-mode") code = ""
        val stop = Cancellation(); cancel = stop
        scope.launch {
            try {
                result = withContext(Dispatchers.IO) {
                    val text = StringBuilder()
                    try {
                        val exit = TerminalHost.getBridge().runAdb(args, ToolOutput { text.append(it) }, stop)
                        text.toString().trim().ifBlank { if (exit == 0) "Done." else "Failed ($exit)." }
                    } catch (e: Throwable) {
                        var error = e.message ?: e.javaClass.simpleName
                        if (args.firstOrNull() in setOf("pair", "pair-local")) error =
                            error.replace(args.last(), "[redacted]")
                        if (error.contains(
                                "refused",
                                ignoreCase = true
                            )
                        ) error += "\nThe TCP port is not accepting connections. Keep the Android pairing dialog open; refresh discovery and verify the current port."
                        error
                    }
                }
                if (!stop.cancelled) refreshConnection(stop)
                else {
                    connectionStatus = "Operation cancelled; connection not verified."; verifiedEndpoint = null
                }
            } finally {
                stop.cancel(); busy = false; cancel = null
            }
        }
    }

    val latestPerform by rememberUpdatedState<(List<String>) -> Unit>({ perform(it) })
    fun openSettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { result = "Open Developer options manually." }
    }

    fun startPairNotification() {
        notification?.close(); notification = null
        val n = AdbPairNotification(
            context,
            onCode = { latestPerform(listOf("pair-local", it)) },
            onStatus = { result = it })
        if (n.start()) {
            notification = n
            result = "Notification ready. Open the pairing-code dialog and enter the code from the notification shade."
            openSettings()
        }
    }
    TerminalWindowDialog(
        onDismissRequest = { if (!busy) onClose() }, title = { Text("Wireless ADB setup") },
        text = {
            Column(
                Modifier.heightIn(max = 530.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Enable Wireless debugging. Use the pairing notification, or keep Android’s pairing-code dialog open in split screen. The connection address is detected automatically for this phone.")
                Button(
                    onClick = { startPairNotification() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Pair from notification") }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { refresh++ }, enabled = !busy) { Text("Refresh discovery") }
                    TextButton(onClick = { openSettings() }, enabled = !busy) { Text("Settings") }
                }
                Text(connectionStatus, style = MaterialTheme.typography.bodyMedium)
                Text(discoveryStatus, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { showBridgeDiagnostics() }, enabled = !busy) { Text("Bridge diagnostics") }
                if (diagnostics.isNotBlank()) SelectionResult(diagnostics)
                if (services.isEmpty()) Text(
                    "No services found yet. Manual entry still works if Android is listening.",
                    style = MaterialTheme.typography.bodySmall
                )
                services.take(16).forEach { service ->
                    OutlinedButton(
                        onClick = {
                            if (service.kind == "Pair") {
                                automaticPair = false; pairAddress = service.address
                            } else {
                                automaticConnect = false; connectAddress = service.address
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("${service.kind}: ${service.name}\n${service.address}") }
                }
                OutlinedTextField(
                    pairAddress,
                    { automaticPair = false; pairAddress = it },
                    label = { Text("Pairing host:port") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    code,
                    { code = it.filter(Char::isDigit).take(6) },
                    label = { Text("Six-digit pairing code") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation()
                )
                TextButton(onClick = {
                    val pasted = runCatching {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                            ?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                    }.getOrNull()
                    if (pasted != null && pasted.matches(Regex("[0-9]{6}"))) code = pasted
                    else result = "Clipboard does not contain a six-digit code."
                }, enabled = !busy) { Text("Paste pairing code") }
                Button(
                    onClick = {
                        if (validEndpoint(pairAddress)) perform(listOf("pair", pairAddress.trim(), code))
                        else perform(listOf("pair-local", code))
                    },
                    enabled = !busy && (validEndpoint(pairAddress) || (automaticPair && pairAddress.isBlank())) && code.matches(
                        Regex("[0-9]{6}")
                    )
                ) { Text("Pair and connect") }
                HorizontalDivider()
                OutlinedTextField(
                    connectAddress,
                    { automaticConnect = false; connectAddress = it },
                    label = { Text("Connection host:port") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(
                        onClick = { perform(listOf("connect", connectAddress.trim())) },
                        enabled = !busy && validEndpoint(connectAddress)
                    ) { Text("Connect") }
                    TextButton(onClick = { perform(listOf("reconnect")) }, enabled = !busy) { Text("Reconnect") }
                }
                Text(
                    "The last connection is saved privately. Local connections are rediscovered automatically if the port changes; remote devices remain manually selected. No pairing code is saved.",
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = {
                    perform(
                        listOf(
                            "connection-mode",
                            if (persistentMode) "on-demand" else "persistent"
                        )
                    )
                }, enabled = !busy && modeKnown) {
                    Text(if (persistentMode) "Connection mode: Persistent" else "Connection mode: On demand")
                }
                Text(
                    if (persistentMode) "Keeps an authenticated connection while CodeAssist is running. Tap the mode to switch back to on demand. Forget endpoint disconnects and clears the saved IP address and port, so ADB will not reconnect until you connect again." else "Connect only when an ADB operation needs it. Tap the mode to keep a persistent connection instead.",
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = { perform(listOf("disconnect")) }, enabled = !busy) { Text("Forget endpoint") }
                if (result.isNotBlank()) SelectionResult(result)
            }
        }, confirmButton = { TextButton(onClick = onClose, enabled = !busy) { Text("Close") } },
        dismissButton = {
            if (busy) TextButton(onClick = {
                cancel?.cancel(); result = "Cancellation requested. Waiting for the operation to finish."
            }) { Text("Cancel operation") }
        })
}

@Composable
private fun SelectionResult(value: String) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(
            value,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

internal data class AdbConnectionStatus(val endpoint: String?, val label: String)

internal fun parseAdbConnectionStatus(output: String): AdbConnectionStatus {
    for (line in output.lineSequence()) {
        val fields = line.trim().split(Regex("\\s+"))
        if (fields.size < 2 || !validEndpoint(fields[0])) continue
        val address = fields[0]
        when (fields[1]) {
            "device" -> return AdbConnectionStatus(address, "Connected to $address")
            "offline" -> return AdbConnectionStatus(address, "Saved endpoint offline: $address")
        }
    }
    return AdbConnectionStatus(null, "No connected device.")
}
