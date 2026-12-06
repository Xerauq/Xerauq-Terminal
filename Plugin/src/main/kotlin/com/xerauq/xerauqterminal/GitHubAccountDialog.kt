package com.xerauq.xerauqterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

@Composable
internal fun GitHubAccountDialog(
    owner: Any,
    project: String,
    onClone: (String) -> Unit
) {
    val context = LocalContext.current

    val account by
    GitHubAuthentication.account.collectAsState()

    val ui by
    GitHubAccountUi.state.collectAsState()

    val storageProblem by
    GitHubAuthentication.storageProblem.collectAsState()

    val busy = ui.busy
    val userCode = ui.userCode
    val status = ui.status

    var showRepositories by remember(account) {
        mutableStateOf(false)
    }

    var showIdentity by remember(project) {
        mutableStateOf(false)
    }

    fun openBrowser(url: String) {
        try {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(url)
                ).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK
                )
            )
        } catch (_: Exception) {
            GitHubAccountUi.setStatus(
                owner,
                "Unable to open your browser."
            )
        }
    }

    fun copyCode(code: String) {
        try {
            val clipboard = context.getSystemService(
                ClipboardManager::class.java
            ) ?: error("Clipboard unavailable.")

            val clip = ClipData.newPlainText(
                "GitHub authorization code",
                code
            )

            clip.description.extras =
            PersistableBundle().apply {
                putBoolean(
                    "android.content.extra.IS_SENSITIVE",
                    true
                )
            }

            clipboard.setPrimaryClip(clip)

            GitHubAccountUi.setStatus(
                owner,
                "Authorization code copied."
            )
        } catch (_: Exception) {
            GitHubAccountUi.setStatus(
                owner,
                "Unable to copy the authorization code."
            )
        }
    }

    fun close() {
        GitHubAccountUi.close(owner)
    }

    if (showIdentity && !busy) {
        GitCommitIdentityDialog(
            project = project,
            suggestedUsername = account,
            onSaved = {
                showIdentity = false

                GitHubAccountUi.setStatus(
                    owner,
                    "Git commit identity saved to Command Library > Favorites."
                )
            },
            onClose = {
                showIdentity = false
            }
        )

        return
    }

    if (showRepositories && account != null) {
        GitHubRepositoriesDialog(
            project = project,
            onClose = {
                showRepositories = false
            },
            onClone = onClone
        )

        return
    }

    TerminalWindowDialog(
        floatingActions = true,
        onDismissRequest = {
            GitHubAccountUi.close(
                owner,
                cancelPending = false
            )
        },
        properties = DialogProperties(
            dismissOnBackPress = !busy,
            dismissOnClickOutside = !busy,
            securePolicy =
            SecureFlagPolicy.SecureOn
        ),
        title = {
            Text("GitHub account")
        },
        text = {
            TerminalFloatingWindowBody(
                spacing = 12.dp
            ) {
                val login = account
                val code = userCode

                if (login != null) {
                    Text(
                        "Connected to GitHub",
                        style =
                        MaterialTheme.typography.titleMedium,
                        fontWeight =
                        FontWeight.SemiBold
                    )

                    Text(
                        "@$login",
                        style =
                        MaterialTheme.typography.bodyLarge
                    )

                    Text(
                        "Authentication: GitHub App device authorization",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Text(
                        "Session: Connected",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Button(
                        onClick = {
                            showRepositories = true
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Browse repositories")
                    }

                    Text(
                        "Your GitHub account is available to all local terminal projects in this session. Each Git command uses its own working directory and repository."
                    )

                    Text(
                        "Your GitHub sign-in is saved securely on this device and restored when you reopen the terminal. You can sign out at any time.",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    OutlinedButton(
                        onClick = {
                            openBrowser(
                                GitHubAuthentication.INSTALL_URL
                            )
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Manage repository access")
                    }

                    OutlinedButton(
                        onClick = {
                            openBrowser(
                                GitHubAuthentication.AUTHORIZATION_SETTINGS_URL
                            )
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Manage GitHub authorization")
                    }

                    OutlinedButton(
                        onClick = {
                            GitHubAccountUi.signOut(owner)
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Sign out")
                    }
                } else if (busy && code != null) {
                    Text(
                        "Complete authorization in your browser."
                    )

                    Text(
                        code,
                        style =
                        MaterialTheme.typography.headlineMedium,
                        fontFamily =
                        FontFamily.Monospace,
                        fontWeight =
                        FontWeight.Bold
                    )

                    OutlinedButton(
                        onClick = {
                            copyCode(code)
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Copy code")
                    }

                    Text(
                        GitHubAuthentication.DEVICE_URL,
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Button(
                        onClick = {
                            openBrowser(
                                GitHubAuthentication.DEVICE_URL
                            )
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Open GitHub")
                    }

                    Text(
                        "Enter only the code displayed in this dialog. Confirm that GitHub identifies the application as Xerauq Terminal. Never enter a device code supplied by another person.",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    LinearProgressIndicator(
                        modifier =
                        Modifier.fillMaxWidth()
                    )

                    Text(
                        "Waiting for GitHub authorization…",
                        style =
                        MaterialTheme.typography.bodySmall
                    )
                } else if (busy) {
                    LinearProgressIndicator(
                        modifier =
                        Modifier.fillMaxWidth()
                    )

                    Text(
                        "Requesting secure GitHub authorization…"
                    )
                } else {
                    if (ui.requestedByGit) {
                        Text(
                            "Authentication required",
                            style =
                            MaterialTheme.typography.titleMedium,
                            fontWeight =
                            FontWeight.SemiBold
                        )

                        Text(
                            "Your Git command requires GitHub authentication. Connect your account, then run the command again."
                        )
                    } else {
                        Text(
                            "Connect your GitHub account to clone, fetch, pull and push authorized repositories."
                        )
                    }

                    Text(
                        "Your GitHub password is never requested or collected by Xerauq Terminal."
                    )

                    Button(
                        onClick = {
                            GitHubAccountUi.start(owner)
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Continue with GitHub")
                    }

                    OutlinedButton(
                        onClick = {
                            openBrowser(
                                GitHubAuthentication.INSTALL_URL
                            )
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Authorize repository access")
                    }
                }

                if (!busy) {
                    OutlinedButton(
                        onClick = {
                            showIdentity = true
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Git commit identity")
                    }
                }

                storageProblem?.let { problem ->
                    Text(
                        problem,
                        style =
                        MaterialTheme.typography.bodySmall,
                        color =
                        MaterialTheme.colorScheme.error
                    )

                    if (account == null && !busy) {
                        OutlinedButton(
                            onClick = {
                                GitHubAccountUi.signOut(owner)
                            },
                            modifier =
                            Modifier.fillMaxWidth()
                        ) {
                            Text("Clear saved sign-in")
                        }
                    }
                }

                if (status.isNotBlank()) {
                    Text(
                        status,
                        style =
                        MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            FilledTonalButton(
                onClick = { close() }
            ) {
                Text(
                    if (busy) "Cancel" else "Close"
                )
            }
        }
    )
}
