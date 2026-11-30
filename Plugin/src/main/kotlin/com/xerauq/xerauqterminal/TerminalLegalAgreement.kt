package com.xerauq.xerauqterminal

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.security.MessageDigest

private const val TERMINAL_PACKAGE = "com.xerauq.xerauqterminal"
private const val LEGAL_PREFS = "$TERMINAL_PACKAGE.legal"
private const val ACCEPTED_REVISION = "accepted_documents_sha256"
private const val ACCEPTED_AT = "accepted_at_ms"

private data class LegalDocuments(val terms: String, val privacy: String, val revision: String)

private fun readLegalDocuments(context: Context): LegalDocuments {
    val assets = if (context.packageName == TERMINAL_PACKAGE) context.assets
    else context.packageManager.getResourcesForApplication(TERMINAL_PACKAGE).assets
    val terms = assets.open("legal/proprietary-license.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
    val privacy = assets.open("legal/privacy-policy.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
    require(terms.isNotBlank() && privacy.isNotBlank()) { "Missing legal document" }
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(terms.toByteArray(Charsets.UTF_8))
    digest.update(0.toByte())
    val revision = digest.digest(privacy.toByteArray(Charsets.UTF_8)).joinToString("") {
        (it.toInt() and 0xff).toString(16).padStart(2, '0')
    }
    return LegalDocuments(terms, privacy, revision)
}

private object TerminalLegalStore {
    private val states = mutableMapOf<String, MutableState<String?>>()

    @Synchronized
    fun state(context: Context): MutableState<String?> {
        val app = context.applicationContext
        return states.getOrPut(app.packageName) {
            mutableStateOf(
                app.getSharedPreferences(LEGAL_PREFS, Context.MODE_PRIVATE)
                    .getString(ACCEPTED_REVISION, null)
            )
        }
    }

    @Synchronized
    fun accept(context: Context, revision: String): Boolean {
        val app = context.applicationContext
        val state = state(context)
        val saved = app.getSharedPreferences(LEGAL_PREFS, Context.MODE_PRIVATE).edit()
            .putString(ACCEPTED_REVISION, revision)
            .putLong(ACCEPTED_AT, System.currentTimeMillis()).commit()
        if (saved) state.value = revision
        return saved
    }
}

@Composable
internal fun TerminalLegalGate(onBack: (() -> Unit)?): Boolean {
    val context = LocalContext.current
    var retry by remember(context) { mutableStateOf(0) }
    val loaded = remember(context, retry) {
        runCatching { readLegalDocuments(context) to TerminalLegalStore.state(context) }
    }
    val pair = loaded.getOrNull()
    if (pair != null && pair.second.value == pair.first.revision) return true

    var showPrompt by remember(context, retry) { mutableStateOf(true) }
    var saveError by remember(context, retry) { mutableStateOf(false) }
    val appearance by remember(context) { TerminalAppearanceStore.state(context) }
    val palette = remember(appearance.theme, appearance.accentOverride, appearance.highContrastConsole) {
        terminalPalette(appearance)
    }
    MaterialTheme(colorScheme = palette.scheme()) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Xerauq Terminal", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (pair == null) "The bundled legal documents or local preferences could not be opened. Terminal is unavailable until they can be read."
                    else "Review and accept the Terms of Use and acknowledge the Privacy Policy to use Terminal."
                )
                Button(onClick = {
                    if (pair == null) retry++ else {
                        saveError = false; showPrompt = true
                    }
                }) {
                    Text(if (pair == null) "Retry" else "Review Terms & Privacy")
                }
                if (onBack != null) TextButton(onClick = onBack) { Text("Back") }
            }
        }
        if (pair != null && showPrompt) {
            TerminalWindowDialog(
                onDismissRequest = { showPrompt = false },
                title = { Text("Terms & Privacy") },
                text = {
                    LegalDocumentContent(pair.first, accepting = true, saveError = saveError)
                },
                confirmButton = {
                    TextButton(onClick = {
                        val saved =
                            runCatching { TerminalLegalStore.accept(context, pair.first.revision) }.getOrDefault(false)
                        if (saved) showPrompt = false else saveError = true
                    }) { Text("Accept & continue") }
                },
                dismissButton = { TextButton(onClick = { showPrompt = false }) { Text("Decline") } }
            )
        }
    }
    return false
}

@Composable
internal fun TerminalLegalReviewDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val documents = remember(context) { runCatching { readLegalDocuments(context) }.getOrNull() }
    TerminalWindowDialog(
        onDismissRequest = onClose, title = { Text("Terms & Privacy") },
        text = {
            if (documents == null) Text("Unable to open the bundled legal documents. You can also read them in the standalone Xerauq Terminal application.")
            else LegalDocumentContent(documents, accepting = false, saveError = false)
        }, confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}

@Composable
private fun LegalDocumentContent(documents: LegalDocuments, accepting: Boolean, saveError: Boolean) {
    var privacySelected by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (accepting) Text(
            "By continuing, you accept the Terms of Use and acknowledge the Privacy Policy. Advertising privacy choices are separate.",
            style = MaterialTheme.typography.bodyMedium
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!privacySelected) {
                FilledTonalButton(
                    onClick = { privacySelected = false },
                    modifier = Modifier.weight(1f)
                ) { Text("Terms") }
                OutlinedButton(onClick = { privacySelected = true }, modifier = Modifier.weight(1f)) { Text("Privacy") }
            } else {
                OutlinedButton(onClick = { privacySelected = false }, modifier = Modifier.weight(1f)) { Text("Terms") }
                FilledTonalButton(
                    onClick = { privacySelected = true },
                    modifier = Modifier.weight(1f)
                ) { Text("Privacy") }
            }
        }
        key(privacySelected) {
            Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(
                        if (privacySelected) documents.privacy else documents.terms,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        if (saveError) Text(
            "Could not save your acceptance. Please try again.",
            color = MaterialTheme.colorScheme.error
        )
    }
}
