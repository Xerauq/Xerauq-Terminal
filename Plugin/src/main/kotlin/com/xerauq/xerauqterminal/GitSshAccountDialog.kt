package com.xerauq.xerauqterminal

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GitSshAccountDialog(
    project: String,
    onClose: () -> Unit
) {
    val active by
    GitSshTransport.settings.collectAsState()

    var host by remember {
        mutableStateOf(
            active?.host ?: "github.com"
        )
    }

    var port by remember {
        mutableStateOf(
            active?.port?.toString() ?: "22"
        )
    }

    var user by remember {
        mutableStateOf(
            active?.user ?: "git"
        )
    }

    var fingerprint by remember {
        mutableStateOf(
            active?.fingerprint
            ?: "SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU"
        )
    }

    var algorithm by remember {
        mutableStateOf(
            active?.algorithm ?: "ssh-ed25519"
        )
    }

    var keyPath by remember {
        mutableStateOf(
            active?.keyPath.orEmpty()
        )
    }

    var message by remember {
        mutableStateOf("")
    }

    var algorithmsOpen by remember {
        mutableStateOf(false)
    }

    var profilesExpanded by remember {
        mutableStateOf(false)
    }

    var keysExpanded by remember {
        mutableStateOf(false)
    }

    var profiles by remember {
        mutableStateOf(
            emptyList<Pair<String, RemoteSeed>>()
        )
    }

    var keys by remember {
        mutableStateOf(
            emptyList<RemoteTools.Generated>()
        )
    }

    // Credentials must not use saveable Compose state.
    val secret = remember {
        TextFieldState()
    }

    fun clearSecret() {
        secret.edit {
            replace(0, length, "")
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            clearSecret()
        }
    }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val home =
                TerminalHost.remotePrivateDir()

                RemoteTools.profiles(home)
                .filter {
                    it.second.keyPath.isNotBlank()
                } to RemoteTools.keys(home)
            }
        }

        loaded.onSuccess {
            profiles = it.first
            keys = it.second
        }.onFailure {
            message =
            "Unable to load saved SSH profiles or generated keys."
        }
    }

    fun close() {
        clearSecret()
        onClose()
    }

    fun useGitHubPreset() {
        clearSecret()

        host = "github.com"
        port = "22"
        user = "git"

        fingerprint =
        "SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU"

        algorithm = "ssh-ed25519"

        message =
        "GitHub SSH settings selected. Verify the server fingerprint against GitHub's official documentation."
    }

    val portNumber = port.toIntOrNull()

    val valid =
    host.isNotBlank() &&
    user.isNotBlank() &&
    portNumber != null &&
    portNumber in 1..65535 &&
    RemoteSyntax.validFingerprint(
        fingerprint.trim()
    ) &&
    keyPath.isNotBlank()

    TerminalWindowDialog(
        floatingActions = true,
        stableKeyboardLayout = true,
        onDismissRequest = {
            close()
        },
        properties = DialogProperties(
            securePolicy =
            SecureFlagPolicy.SecureOn
        ),
        title = {
            Text("Git SSH authentication")
        },
        text = {
            TerminalFloatingWindowBody(
                spacing = 10.dp
            ) {
                val focusManager = LocalFocusManager.current
                val current = active

                if (current != null) {
                    Text(
                        "Git SSH configured",
                        style =
                        MaterialTheme.typography.titleMedium
                    )

                    Text(
                        "${current.user}@${current.host}:${current.port}",
                        style =
                        MaterialTheme.typography.bodyMedium
                    )

                    Text(
                        "Credentials are available for matching Git SSH remotes. The server and key are verified when a Git command connects.",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    OutlinedButton(
                        onClick = {
                            GitSshTransport.clear()
                            clearSecret()

                            message =
                            "Git SSH authentication locked."
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Lock Git SSH")
                    }

                    HorizontalDivider()
                }

                Text(
                    "Use an SSH private key for Git clone, fetch, pull and push operations. Git SSH is independent of your GitHub browser sign-in.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    onClick = {
                        useGitHubPreset()
                    },
                    modifier =
                    Modifier.fillMaxWidth()
                ) {
                    Text("Use GitHub SSH settings")
                }

                if (profiles.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            profilesExpanded =
                            !profilesExpanded
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (profilesExpanded) {
                                "Hide saved SSH profiles"
                            } else {
                                "Select saved SSH profile"
                            }
                        )
                    }

                    if (profilesExpanded) {
                        profiles.forEach { (label, profile) ->
                            TextButton(
                                onClick = {
                                    clearSecret()

                                    host = profile.host
                                    port = profile.port
                                    user = profile.user

                                    fingerprint =
                                    profile.fingerprint

                                    algorithm =
                                    profile.algorithm

                                    keyPath =
                                    profile.keyPath

                                    profilesExpanded = false

                                    message =
                                    "Saved SSH profile selected. Verify its server fingerprint."
                                },
                                modifier =
                                Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    RemoteSyntax.safe(label)
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = host,
                    onValueChange = {
                        host = it
                    },
                    label = {
                        Text("SSH hostname")
                    },
                    singleLine = true,
                    modifier =
                    Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = port,
                    onValueChange = {
                        port = it
                    },
                    label = {
                        Text("SSH port")
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType =
                        KeyboardType.Number
                    ),
                    modifier =
                    Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = user,
                    onValueChange = {
                        user = it
                    },
                    label = {
                        Text("SSH username")
                    },
                    singleLine = true,
                    modifier =
                    Modifier.fillMaxWidth()
                )

                Box {
                    OutlinedButton(
                        onClick = {
                            algorithmsOpen = true
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Host key algorithm: $algorithm"
                        )
                    }

                    TerminalDropdownMenu(
                        expanded = algorithmsOpen,
                        onDismissRequest = {
                            algorithmsOpen = false
                        }
                    ) {
                        RemoteSyntax.algorithms.forEach {
                            option ->
                            DropdownMenuItem(
                                text = {
                                    Text(option)
                                },
                                onClick = {
                                    algorithm = option
                                    algorithmsOpen = false
                                }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = fingerprint,
                    onValueChange = {
                        fingerprint = it
                    },
                    label = {
                        Text("Server SHA256 fingerprint")
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            focusManager.clearFocus(force = true)
                            defaultKeyboardAction(ImeAction.Done)
                        }
                    ),
                    modifier =
                    Modifier.fillMaxWidth()
                )

                Text(
                    "Verify the fingerprint using the Git provider's official documentation or your server administrator. Unknown or changed fingerprints are never accepted automatically.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                if (keys.isNotEmpty()) {
                    OutlinedButton(
                        onClick = {
                            keysExpanded =
                            !keysExpanded
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (keysExpanded) {
                                "Hide generated keys"
                            } else {
                                "Select generated SSH key"
                            }
                        )
                    }

                    if (keysExpanded) {
                        keys.forEach { key ->
                            TextButton(
                                onClick = {
                                    clearSecret()

                                    keyPath = key.path
                                    keysExpanded = false

                                    message =
                                    "Generated SSH key selected."
                                },
                                modifier =
                                Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    RemoteSyntax.safe(
                                        File(key.path)
                                        .parentFile
                                        ?.name
                                        ?: "SSH key"
                                    )
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = keyPath,
                    onValueChange = {
                        keyPath = it
                    },
                    label = {
                        Text("Private key file path")
                    },
                    singleLine = true,
                    modifier =
                    Modifier.fillMaxWidth()
                )

                OutlinedSecureTextField(
                    state = secret,
                    label = {
                        Text("Private key passphrase")
                    },
                    textObfuscationMode =
                    TextObfuscationMode.Hidden,
                    keyboardOptions =
                    KeyboardOptions(
                        keyboardType =
                        KeyboardType.Password,
                        autoCorrectEnabled = false
                    ),
                    modifier =
                    Modifier.fillMaxWidth()
                )

                Text(
                    "Leave the passphrase blank only if the selected private key is not encrypted. Passphrases are never written to persistent storage.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                Button(
                    enabled = valid,
                    onClick = {
                        val passphrase =
                        secret.text.toString()
                        .toByteArray(
                            Charsets.UTF_8
                        )

                        try {
                            val privateKey =
                            RemoteSyntax.localPath(
                                File(project),
                                keyPath.trim()
                            )

                            GitSshTransport.enable(
                                GitSshTransport.Settings(
                                    host = host.trim(),
                                    port = portNumber
                                    ?: error(
                                        "Invalid SSH port."
                                    ),
                                    user = user.trim(),
                                    fingerprint =
                                    fingerprint.trim(),
                                    algorithm = algorithm,
                                    keyPath =
                                    privateKey.absolutePath
                                ),
                                passphrase
                            )

                            message =
                            "Git SSH configured. Use an SSH repository URL to connect."
                        } catch (e: IllegalArgumentException) {
                            message =
                            e.message
                            ?: "Invalid Git SSH settings."
                        } catch (_: Exception) {
                            message =
                            "Unable to configure Git SSH."
                        } finally {
                            passphrase.fill(0)
                            clearSecret()
                        }
                    },
                    modifier =
                    Modifier.fillMaxWidth()
                ) {
                    Text("Enable Git SSH")
                }

                if (message.isNotBlank()) {
                    Text(
                        message,
                        style =
                        MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            FilledTonalButton(
                onClick = {
                    close()
                }
            ) {
                Text("Close")
            }
        }
    )
}
