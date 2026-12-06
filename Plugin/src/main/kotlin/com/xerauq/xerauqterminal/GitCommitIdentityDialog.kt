package com.xerauq.xerauqterminal

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private object GitIdentityFavorite {

    const val NAME = "Set Git commit identity"

    private const val COMMAND_PREFIX =
    "git config --local user.name "

    private const val COMMAND_SEPARATOR =
    " && git config --local user.email "

    data class Identity(
        val username: String,
        val email: String
    )

    private fun projectPath(
        project: String
    ): String {
        return File(project).absolutePath
    }

    private fun configPrefix(
        project: String
    ): String {
        return "git -C " +
        shellQuote(projectPath(project)) +
        " config --local "
    }

    private fun commandPrefix(
        project: String
    ): String {
        val gitDirectory = File(
            projectPath(project),
            ".git"
        )

        return "test -e " +
        shellQuote(gitDirectory.absolutePath) +
        " && " +
        configPrefix(project) +
        "user.name "
    }

    private fun commandSeparator(
        project: String
    ): String {
        return " && " +
        configPrefix(project) +
        "user.email "
    }

    private fun unquote(
        encoded: String
    ): String? {
        if (encoded.length < 2 ||
            !encoded.startsWith("'") ||
            !encoded.endsWith("'")
        ) {
            return null
        }

        val decoded = encoded
        .substring(1, encoded.length - 1)
        .replace("'\\''", "'")

        return decoded.takeIf {
            shellQuote(it) == encoded
        }
    }

    fun read(
        project: String,
        entry: SavedCommand
    ): Identity? {
        if (entry.kind != SavedCommandKind.FAVORITE ||
            entry.name != NAME
        ) {
            return null
        }

        val currentFormat =
        entry.body.startsWith(COMMAND_PREFIX)

        val prefix =
        if (currentFormat) {
            COMMAND_PREFIX
        } else {
            commandPrefix(project)
        }

        val separator =
        if (currentFormat) {
            COMMAND_SEPARATOR
        } else {
            commandSeparator(project)
        }

        if (!entry.body.startsWith(prefix)) {
            return null
        }

        val remainder =
        entry.body.removePrefix(prefix)

        val split =
        remainder.lastIndexOf(separator)

        if (split < 0) {
            return null
        }

        val username = unquote(
            remainder.substring(0, split)
        ) ?: return null

        val email = unquote(
            remainder.substring(
                split + separator.length
            )
        ) ?: return null

        return Identity(
            username,
            email
        )
    }

    fun create(
        usernameInput: String,
        emailInput: String
    ): SavedCommand {
        val username = usernameInput.trim()
        val email = emailInput.trim()

        require(
            username.isNotBlank() &&
            username.length <= 160 &&
            !username.startsWith("-") &&
            username.none {
                it.isISOControl() ||
                it == '<' ||
                it == '>'
            }
        ) {
            "Enter a valid Git username of up to 160 characters."
        }

        require(
            email.length <= 254 &&
            !email.startsWith("-") &&
            email.none {
                it.isWhitespace() ||
                it.isISOControl()
            } &&
            Regex(
                "[^\\s<>@]+@[^\\s<>@]+"
            ).matches(email)
        ) {
            "Enter a valid commit email address."
        }

        val body =
        COMMAND_PREFIX +
        shellQuote(username) +
        COMMAND_SEPARATOR +
        shellQuote(email)

        return CommandProductivity.validate(
            SavedCommand(
                kind = SavedCommandKind.FAVORITE,
                name = NAME,
                body = body
            )
        )
    }
}

@Composable
internal fun GitCommitIdentityDialog(
    project: String,
    suggestedUsername: String?,
    onSaved: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val initial = remember(project) {
        runCatching {
            CommandProductivityStore.profile(
                context,
                project
            )
        }
    }

    val existing = remember(initial) {
        initial.getOrNull()
        ?.entries
        ?.firstOrNull {
            it.kind == SavedCommandKind.FAVORITE &&
            it.name == GitIdentityFavorite.NAME
        }
    }

    val previous = remember(project, existing) {
        existing?.let {
            GitIdentityFavorite.read(
                project,
                it
            )
        }
    }

    val conflictingFavorite =
    existing != null && previous == null

    var username by remember(project) {
        mutableStateOf(
            previous?.username
            ?: suggestedUsername.orEmpty()
        )
    }

    var email by remember(project) {
        mutableStateOf(
            previous?.email.orEmpty()
        )
    }

    var saving by remember {
        mutableStateOf(false)
    }

    var message by remember(project) {
        mutableStateOf("")
    }

    val ready =
    initial.isSuccess &&
    !conflictingFavorite

    fun close() {
        if (!saving) {
            onClose()
        }
    }

    fun openEmailSettings() {
        try {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        "https://github.com/settings/emails"
                    )
                ).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK
                )
            )
        } catch (_: Exception) {
            message =
            "Unable to open GitHub email settings."
        }
    }

    fun save() {
        if (!ready || saving) {
            return
        }

        saving = true
        message = ""

        scope.launch {
            try {
                val entry =
                GitIdentityFavorite.create(
                    username,
                    email
                )

                withContext(Dispatchers.IO) {
                    CommandProductivityStore.save(
                        context.applicationContext,
                        project,
                        entry,
                        existing
                    )
                }

                onSaved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                message =
                e.message
                ?: "Invalid Git identity settings."
            } catch (_: Exception) {
                message =
                "Unable to save the Git identity favorite. Please try again."
            } finally {
                saving = false
            }
        }
    }

    TerminalWindowDialog(
        floatingActions = true,
        stableKeyboardLayout = true,
        onDismissRequest = {
            close()
        },
        properties = DialogProperties(
            dismissOnBackPress = !saving,
            dismissOnClickOutside = !saving,
            securePolicy =
            SecureFlagPolicy.SecureOn
        ),
        title = {
            Text("Git commit identity")
        },
        text = {
            TerminalFloatingWindowBody(
                spacing = 10.dp
            ) {
                Text(
                    "Current project",
                    style =
                    MaterialTheme.typography.titleSmall,
                    fontWeight =
                    FontWeight.SemiBold
                )

                Text(
                    File(project).name,
                    style =
                    MaterialTheme.typography.bodyLarge
                )

                Text(
                    File(project).absolutePath,
                    style =
                    MaterialTheme.typography.bodySmall,
                    color =
                    MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                Text(
                    "Configure the name and email associated with your Git commits. These settings are separate from GitHub sign-in.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        message = ""
                    },
                    enabled = ready && !saving,
                    label = {
                        Text("Git username")
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false
                    ),
                    modifier =
                    Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = email,
                    onValueChange = {
                        email = it
                        message = ""
                    },
                    enabled = ready && !saving,
                    label = {
                        Text("Commit email")
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        autoCorrectEnabled = false
                    ),
                    modifier =
                    Modifier.fillMaxWidth()
                )

                Text(
                    "Use an email associated with your GitHub account. If email privacy is enabled, use the exact noreply address provided by GitHub.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    enabled = !saving,
                    onClick = {
                        openEmailSettings()
                    },
                    modifier =
                    Modifier.fillMaxWidth()
                ) {
                    Text("GitHub email settings")
                }

                HorizontalDivider()

                Text(
                    "Command library",
                    style =
                    MaterialTheme.typography.titleSmall,
                    fontWeight =
                    FontWeight.SemiBold
                )

                Text(
                    GitIdentityFavorite.NAME,
                    style =
                    MaterialTheme.typography.bodyMedium
                )

                Text(
                    "Your identity will be saved as a reusable favorite for this project. Open Command Library, select Favorites, tap Use, then Run to apply it.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                Text(
                    "When you run the command, it updates the local Git configuration of the repository you are currently working in. Saving does not execute anything or change existing commits.",
                    style =
                    MaterialTheme.typography.bodySmall
                )

                if (previous != null) {
                    Text(
                        "Saving will update your existing Git commit identity favorite without creating a duplicate.",
                        style =
                        MaterialTheme.typography.bodySmall
                    )
                }

                if (conflictingFavorite) {
                    Text(
                        "A different favorite already uses this name. It has not been modified. Review it in the Command Library before saving an identity favorite.",
                        style =
                        MaterialTheme.typography.bodySmall,
                        color =
                        MaterialTheme.colorScheme.error
                    )
                }

                if (initial.isFailure) {
                    Text(
                        "Unable to read this project's Command Library.",
                        style =
                        MaterialTheme.typography.bodySmall,
                        color =
                        MaterialTheme.colorScheme.error
                    )
                }

                Text(
                    "Saved commands are stored locally using the existing Command Library storage. Do not enter passwords or access tokens.",
                    style =
                    MaterialTheme.typography.bodySmall,
                    color =
                    MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (saving) {
                    LinearProgressIndicator(
                        modifier =
                        Modifier.fillMaxWidth()
                    )
                }

                if (message.isNotBlank()) {
                    Text(
                        message,
                        style =
                        MaterialTheme.typography.bodySmall,
                        color =
                        MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            FilledTonalButton(
                enabled =
                ready &&
                !saving &&
                username.isNotBlank() &&
                email.isNotBlank(),
                onClick = {
                    save()
                }
            ) {
                Text(
                    if (saving) {
                        "Saving…"
                    } else if (previous != null) {
                        "Update favorite"
                    } else {
                        "Save favorite"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                enabled = !saving,
                onClick = {
                    close()
                }
            ) {
                Text("Cancel")
            }
        }
    )
}
