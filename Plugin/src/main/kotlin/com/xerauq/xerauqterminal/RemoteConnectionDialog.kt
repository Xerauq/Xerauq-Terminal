package com.xerauq.xerauqterminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RemoteConnectionDialog(
    seed: RemoteSeed,
    project: String,
    onClose: () -> Unit,
    onConnect: (RemoteRequest) -> Unit
) {
    var host by remember(seed) { mutableStateOf(seed.host) }
    var port by remember(seed) { mutableStateOf(seed.port) }
    var user by remember(seed) { mutableStateOf(seed.user) }
    var fingerprint by remember(seed) { mutableStateOf(seed.fingerprint) }
    var algorithm by remember(seed) { mutableStateOf(seed.algorithm) }
    var algorithmsOpen by remember { mutableStateOf(false) }
    var keyAuth by remember(seed) { mutableStateOf(seed.keyPath.isNotBlank()) }
    var keyPath by remember(seed) { mutableStateOf(seed.keyPath) }
    var profileName by remember(seed) { mutableStateOf("") }
    var profileStatus by remember(seed) { mutableStateOf("") }
    // Do not use rememberTextFieldState (saveable): credentials must stay in memory only.
    val secureSecret = remember(seed) { TextFieldState() }
    var showSecret by remember(seed) { mutableStateOf(false) }
    val formScroll = rememberScrollState()

    fun clearSecret() {
        secureSecret.edit { replace(0, length, "") }
        showSecret = false
    }

    val portNumber = port.toIntOrNull()
    val valid =
    host.isNotBlank() && host.length <= 253 && host.none { it.isWhitespace() || it.isISOControl() || it in "@/\\[]" } &&
    user.isNotBlank() && user.length <= 256 && user.none { it.isISOControl() } &&
    portNumber != null && portNumber in 1..65535 && RemoteSyntax.validFingerprint(fingerprint.trim()) &&
    (!keyAuth || keyPath.isNotBlank())

    fun dismiss() {
        clearSecret(); onClose()
    }
    TerminalWindowDialog(
        onDismissRequest = { dismiss() },
        stableKeyboardLayout = true,
        properties = DialogProperties(
            securePolicy = if (showSecret) {
                SecureFlagPolicy.SecureOn
            } else {
                SecureFlagPolicy.Inherit
            }
        ),
        title = { Text(if (seed.sftp) "New SFTP connection" else "New SSH connection") },
        text = {
            val footerSpace = LocalRemoteFooterSpace.current
            val footerPixels = with(LocalDensity.current) { footerSpace.toPx() }
            val originalBringIntoView = LocalBringIntoViewSpec.current
            val formBringIntoView = remember(originalBringIntoView, footerPixels) {
                object : BringIntoViewSpec {
                    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                        val available = (containerSize - footerPixels).coerceAtLeast(1f)
                        return originalBringIntoView.calculateScrollDistance(offset, size, available)
                    }
                }
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides formBringIntoView) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 460.dp + footerSpace)
                    .verticalScroll(formScroll).padding(bottom = footerSpace),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CompositionLocalProvider(LocalBringIntoViewSpec provides originalBringIntoView) {
                        Text(
                            "Connect directly to an SSH server. Passwords and passphrases are not saved. Connection details can be saved separately as a profile.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            host,
                            { host = it },
                            label = { Text("Host or IP address") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            port,
                            { port = it },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            user,
                            { user = it },
                            label = { Text("Username") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Host identity", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Obtain the server's SHA256 host-key fingerprint from its administrator or a trusted server console. An unverified or mismatched key is rejected before authentication. Select its key type if Auto negotiates a different key.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            fingerprint,
                            { fingerprint = it },
                            label = { Text("SHA256 host fingerprint") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            isError = fingerprint.isNotBlank() && !RemoteSyntax.validFingerprint(fingerprint.trim())
                        )
                        Box {
                            TextButton(onClick = { algorithmsOpen = true }) { Text("Host key: $algorithm ▾") }
                            TerminalDropdownMenu(
                                expanded = algorithmsOpen,
                                onDismissRequest = { algorithmsOpen = false }) {
                                RemoteSyntax.algorithms.forEach { value ->
                                    DropdownMenuItem(
                                        text = { Text(value) },
                                        onClick = { algorithm = value; algorithmsOpen = false })
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (!keyAuth) FilledTonalButton(onClick = {}) { Text("Password") } else TextButton(onClick = {
                                    keyAuth = false; clearSecret()
                            }) { Text("Password") }
                            if (keyAuth) FilledTonalButton(onClick = {}) { Text("Private key") } else TextButton(onClick = {
                                    keyAuth = true; clearSecret()
                            }) { Text("Private key") }
                        }
                        if (keyAuth) OutlinedTextField(
                            keyPath,
                            { keyPath = it },
                            label = { Text("Private key file path") },
                            supportingText = { Text("Absolute path or relative to this project. Keep private keys out of shared project repositories.") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        val eye: @Composable () -> Unit = {
                            val description =
                            if (showSecret) "Hide password or passphrase" else "Show password or passphrase"
                            IconButton(onClick = {
                                    showSecret = !showSecret
                                }, modifier = Modifier.semantics { contentDescription = description }) {
                                RemoteSecretEye(visible = showSecret)
                            }
                        }

                        OutlinedSecureTextField(
                            state = secureSecret,
                            label = { Text(if (keyAuth) "Key passphrase (optional)" else "Password") },
                            textObfuscationMode = if (showSecret) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                autoCorrectEnabled = false
                            ),
                            trailingIcon = eye,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            profileName,
                            { profileName = it },
                            label = { Text("Profile name (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(enabled = valid && profileName.isNotBlank(), onClick = {
                                profileStatus = runCatching {
                                    RemoteTools.saveProfile(
                                        TerminalHost.remotePrivateDir(),
                                        profileName.trim(),
                                        RemoteSeed(
                                            seed.sftp,
                                            user.trim(),
                                            host.trim(),
                                            port,
                                            fingerprint.trim(),
                                            algorithm,
                                            if (keyAuth) RemoteSyntax.localPath(
                                                java.io.File(project),
                                                keyPath
                                            ).absolutePath else ""
                                        )
                                    )
                                    "Profile saved. No password or passphrase stored."
                                }.getOrElse { it.message ?: "Cannot save profile." }
                        }) { Text("Save connection profile") }
                        if (profileStatus.isNotEmpty()) Text(profileStatus, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                    val request = RemoteRequest(
                        seed.sftp,
                        host.trim(),
                        portNumber ?: return@TextButton,
                        user.trim(),
                        fingerprint.trim(),
                        algorithm,
                        if (keyAuth) keyPath else "",
                        secureSecret.text.toString().toByteArray(
                            Charsets.UTF_8
                        )
                    )
                    clearSecret(); onConnect(request)
            }) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = { dismiss() }) { Text("Cancel") } }
    )
}

@Composable
private fun RemoteSecretEye(visible: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.8.dp.toPx()
        val eye = Path().apply {
            moveTo(w * .08f, h * .5f)
            cubicTo(w * .28f, h * .14f, w * .72f, h * .14f, w * .92f, h * .5f)
            cubicTo(w * .72f, h * .86f, w * .28f, h * .86f, w * .08f, h * .5f)
            close()
        }
        drawPath(eye, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        drawCircle(color, radius = w * .13f, style = Stroke(width = stroke))
        if (!visible) {
            drawLine(
                color, Offset(w * .12f, h * .12f), Offset(w * .88f, h * .88f),
                strokeWidth = stroke, cap = StrokeCap.Round
            )
        }
    }
}
