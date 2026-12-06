package com.xerauq.xerauqterminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun GitHubRepositoriesDialog(
    project: String,
    onClose: () -> Unit,
    onClone: (String) -> Unit
) {
    val context = LocalContext.current

    val account by
    GitHubAuthentication.account.collectAsState()

    var catalog by remember {
        mutableStateOf<GitHubRepositories.Catalog?>(
            null
        )
    }

    var reload by remember {
        mutableIntStateOf(0)
    }

    var loading by remember {
        mutableStateOf(true)
    }

    var message by remember {
        mutableStateOf("")
    }

    var query by remember {
        mutableStateOf("")
    }

    var visibility by remember {
        mutableStateOf("All")
    }

    var filterOpen by remember {
        mutableStateOf(false)
    }

    var visibleCount by remember {
        mutableIntStateOf(25)
    }

    var selected by remember {
        mutableStateOf<GitHubRepositories.RepositoryEntry?>(
            null
        )
    }

    var destination by remember {
        mutableStateOf("")
    }

    val cancel = remember(reload) {
        Cancellation()
    }

    DisposableEffect(cancel) {
        onDispose {
            cancel.cancel()
        }
    }

    LaunchedEffect(reload) {
        loading = true
        catalog = null
        selected = null
        message = ""

        try {
            val result = withContext(
                Dispatchers.IO
            ) {
                GitHubRepositories.load(
                    cancel
                )
            }

            if (!cancel.cancelled &&
                GitHubAuthentication.isCurrentAccount(
                    result.generation
                )
            ) {
                catalog = result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: GitHubAuthentication.Failure) {
            if (!cancel.cancelled) {
                message =
                e.message
                ?: "Unable to load GitHub repositories."
            }
        } catch (_: Exception) {
            if (!cancel.cancelled) {
                message =
                "Unable to load GitHub repositories. Check your connection and try again."
            }
        } finally {
            if (!cancel.cancelled) {
                loading = false
            }
        }
    }

    LaunchedEffect(account) {
        if (account == null) {
            cancel.cancel()
            catalog = null
            selected = null
            onClose()
        }
    }

    fun refresh() {
        cancel.cancel()

        catalog = null
        selected = null
        visibleCount = 25
        message = ""
        loading = true

        reload++
    }

    fun copyUrl(
        repository: GitHubRepositories.RepositoryEntry
    ) {
        try {
            val clipboard =
            context.getSystemService(
                ClipboardManager::class.java
            ) ?: error(
                "Clipboard unavailable."
            )

            clipboard.setPrimaryClip(
                ClipData.newPlainText(
                    "GitHub repository URL",
                    repository.cloneUrl
                )
            )

            message =
            "HTTPS clone URL copied."
        } catch (_: Exception) {
            message =
            "Unable to copy the repository URL."
        }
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
            message =
            "Unable to open your browser."
        }
    }

    val currentCatalog = catalog

    val validCatalog =
    currentCatalog?.takeIf {
        it.login == account &&
        GitHubAuthentication.isCurrentAccount(
            it.generation
        )
    }

    val filtered = remember(
        validCatalog,
        query,
        visibility
    ) {
        val search = query.trim()

        validCatalog?.repositories
        .orEmpty()
        .filter { repository ->
            (
                visibility == "All" ||
                repository.visibility == visibility
            ) &&
            (
                search.isEmpty() ||
                repository.fullName.contains(
                    search,
                    ignoreCase = true
                ) ||
                repository.description.contains(
                    search,
                    ignoreCase = true
                )
            )
        }
    }

    TerminalWindowDialog(
        floatingActions = true,
        stableKeyboardLayout = true,
        onDismissRequest = onClose,
        properties = DialogProperties(
            securePolicy =
            SecureFlagPolicy.SecureOn
        ),
        title = {
            Text(
                if (selected == null) {
                    "GitHub repositories"
                } else {
                    "Clone repository"
                }
            )
        },
        text = {
            TerminalFloatingWindowBody(
                spacing = 10.dp
            ) {
                val repository = selected

                if (repository != null &&
                    validCatalog != null
                ) {
                    Text(
                        repository.fullName,
                        style =
                        MaterialTheme.typography.titleMedium,
                        fontWeight =
                        FontWeight.SemiBold
                    )

                    Text(
                        repository.visibility +
                        " • " +
                        repository.accessLabel,
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Text(
                        repository.cloneUrl,
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    OutlinedTextField(
                        value = destination,
                        onValueChange = {
                            destination = it
                        },
                        label = {
                            Text(
                                "Destination folder"
                            )
                        },
                        singleLine = true,
                        modifier =
                        Modifier.fillMaxWidth()
                    )

                    Text(
                        "Enter an absolute path or a folder relative to the current project. The destination must be a new folder. Its parent directory must already exist.",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Text(
                        "Cloning opens a new local terminal tab. The current terminal and its files are not replaced.",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Button(
                        enabled =
                        repository.cloneAvailable &&
                        destination.isNotBlank(),
                        onClick = {
                            try {
                                val command =
                                GitHubRepositories.cloneCommand(
                                    catalog = validCatalog,
                                    repository = repository,
                                    project = project,
                                    destination = destination
                                )

                                onClone(command)
                            } catch (e: IllegalArgumentException) {
                                message =
                                RemoteSyntax.safe(
                                    e.message
                                    ?: "Invalid clone destination."
                                )
                            } catch (e: IllegalStateException) {
                                message =
                                RemoteSyntax.safe(
                                    e.message
                                    ?: "Unable to create the clone terminal."
                                )
                            } catch (_: Exception) {
                                message =
                                "Unable to start the repository clone."
                            }
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Clone in new terminal")
                    }

                    OutlinedButton(
                        onClick = {
                            selected = null
                            message = ""
                        },
                        modifier =
                        Modifier.fillMaxWidth()
                    ) {
                        Text("Back to repositories")
                    }
                } else {
                    Text(
                        "Connected as @${account.orEmpty()}",
                        style =
                        MaterialTheme.typography.bodySmall
                    )

                    Row(
                        modifier =
                        Modifier.fillMaxWidth(),
                        horizontalArrangement =
                        Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            enabled = !loading,
                            onClick = {
                                refresh()
                            },
                            modifier =
                            Modifier.weight(1f)
                        ) {
                            Text("Refresh")
                        }

                        OutlinedButton(
                            onClick = {
                                openBrowser(
                                    GitHubAuthentication.INSTALL_URL
                                )
                            },
                            modifier =
                            Modifier.weight(1f)
                        ) {
                            Text("Manage access")
                        }
                    }

                    if (loading) {
                        LinearProgressIndicator(
                            modifier =
                            Modifier.fillMaxWidth()
                        )

                        Text(
                            "Loading authorized GitHub repositories…",
                            style =
                            MaterialTheme.typography.bodySmall
                        )
                    }

                    if (validCatalog != null) {
                        Text(
                            "${validCatalog.repositories.size} authorized repositories across ${validCatalog.installationCount} installations.",
                            style =
                            MaterialTheme.typography.bodySmall
                        )

                        if (
                            validCatalog.suspendedInstallations > 0
                        ) {
                            Text(
                                "${validCatalog.suspendedInstallations} suspended installations were excluded.",
                                style =
                                MaterialTheme.typography.bodySmall
                            )
                        }

                        OutlinedTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                visibleCount = 25
                            },
                            label = {
                                Text("Search repositories")
                            },
                            singleLine = true,
                            modifier =
                            Modifier.fillMaxWidth()
                        )

                        Box {
                            OutlinedButton(
                                onClick = {
                                    filterOpen = true
                                },
                                modifier =
                                Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "Visibility: $visibility"
                                )
                            }

                            TerminalDropdownMenu(
                                expanded = filterOpen,
                                onDismissRequest = {
                                    filterOpen = false
                                }
                            ) {
                                listOf(
                                    "All",
                                    "Public",
                                    "Private",
                                    "Internal",
                                    "Unknown"
                                ).forEach { option ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(option)
                                        },
                                        onClick = {
                                            visibility = option
                                            visibleCount = 25
                                            filterOpen = false
                                        }
                                    )
                                }
                            }
                        }

                        if (
                            validCatalog.repositories.isEmpty()
                        ) {
                            Text(
                                "No authorized repositories were found. Manage repository access on GitHub, then refresh this list."
                            )
                        } else if (
                            filtered.isEmpty()
                        ) {
                            Text(
                                "No repositories match your search."
                            )
                        }

                        filtered.take(
                            visibleCount
                        ).forEach { item ->
                            HorizontalDivider()

                            Text(
                                item.fullName,
                                style =
                                MaterialTheme.typography.titleSmall,
                                fontWeight =
                                FontWeight.SemiBold
                            )

                            Text(
                                item.visibility +
                                if (item.archived) {
                                    " • Archived"
                                } else {
                                    ""
                                },
                                style =
                                MaterialTheme.typography.bodySmall
                            )

                            if (
                                item.description.isNotBlank()
                            ) {
                                Text(
                                    item.description,
                                    style =
                                    MaterialTheme.typography.bodySmall
                                )
                            }

                            if (
                                item.defaultBranch.isNotBlank()
                            ) {
                                Text(
                                    "Default branch: ${item.defaultBranch}",
                                    style =
                                    MaterialTheme.typography.bodySmall
                                )
                            }

                            Text(
                                item.accessLabel,
                                style =
                                MaterialTheme.typography.bodySmall
                            )

                            Text(
                                "App contents permission: ${item.installationContents}",
                                style =
                                MaterialTheme.typography.bodySmall
                            )

                            Row(
                                horizontalArrangement =
                                Arrangement.spacedBy(4.dp)
                            ) {
                                TextButton(
                                    enabled =
                                    item.cloneAvailable,
                                    onClick = {
                                        selected = item

                                        destination =
                                        File(
                                            project,
                                            item.name
                                        ).absolutePath

                                        message = ""
                                    }
                                ) {
                                    Text("Clone")
                                }

                                TextButton(
                                    onClick = {
                                        copyUrl(item)
                                    }
                                ) {
                                    Text("Copy URL")
                                }

                                TextButton(
                                    onClick = {
                                        openBrowser(
                                            item.webUrl
                                        )
                                    }
                                ) {
                                    Text("Open")
                                }
                            }
                        }

                        if (
                            filtered.size > visibleCount
                        ) {
                            OutlinedButton(
                                onClick = {
                                    visibleCount += 25
                                },
                                modifier =
                                Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "Show more (${filtered.size - visibleCount} remaining)"
                                )
                            }
                        }

                        if (filtered.isNotEmpty()) {
                            Text(
                                "Showing ${minOf(visibleCount, filtered.size)} of ${filtered.size} matching repositories.",
                                style =
                                MaterialTheme.typography.bodySmall
                            )
                        }

                        Text(
                            "Reported permissions do not override GitHub branch protection, organization policies or repository restrictions.",
                            style =
                            MaterialTheme.typography.bodySmall
                        )
                    }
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
                onClick = onClose
            ) {
                Text("Close")
            }
        }
    )
}
