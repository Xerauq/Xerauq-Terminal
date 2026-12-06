package com.xerauq.xerauqterminal

import java.io.File
import java.nio.file.Files

internal enum class SavedCommandKind(val label: String) { FAVORITE("Favorites"), ALIAS("Aliases"), MACRO("Macros") }
internal data class SavedCommand(val kind: SavedCommandKind, val name: String, val body: String)
internal data class CommandProfile(
    val historyEnabled: Boolean = false, val history: List<String> = emptyList(),
    val entries: List<SavedCommand> = emptyList()
)

internal object CommandProductivity {
    const val HISTORY_LIMIT = 200
    const val ENTRY_LIMIT = 100
    const val MAX_COMMAND = 4096
    const val MAX_NAME = 48
    private val namePattern = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,47}")
    private val firstWord = Regex("^([A-Za-z_][A-Za-z0-9_.-]*)(?=$|[ \\t])")
    private val pairing = Regex("""\badb\s+(?:(?:-d|-e)\s+|-s\s+\S+\s+)*(?:pair-local|pair)\b""")
    private val sensitive =
    Regex("""(?i)(?:\b(?:password|passwd|passphrase|secret|token|api[_-]?key|authorization|credential|private[_-]?key|access[_-]?key)\b|https?://[^\s/]+@|\bBearer\s+|\b(?:sshpass|su)\b)""")
    private val reserved = setOf(
        "adb",
        "git",
        "xq",
        "python",
        "python3",
        "pip",
        "pip3",
        "venv",
        "deactivate",
        "ssh",
        "sftp",
        "terminal_help",
        "terminal_doctor",
        "terminal_bridge_status",
        "ls",
        "cd",
        "pwd",
        "cat",
        "open",
        "grep",
        "find",
        "echo",
        "printf",
        "exit",
        "exec",
        "alias",
        "unalias",
        "history",
        "export",
        "unset",
        "set",
        "read",
        "eval",
        "source",
        "command",
        "builtin",
        "type",
        "hash",
        "help",
        "test",
        "true",
        "false",
        "return",
        "break",
        "continue",
        "shift",
        "trap",
        "wait",
        "jobs",
        "fg",
        "bg",
        "kill",
        "umask",
        "ulimit",
        "getopts",
        "local",
        "readonly",
        "times",
        "sleep",
        "sh",
        "bash",
        "if",
        "then",
        "else",
        "elif",
        "fi",
        "for",
        "while",
        "until",
        "do",
        "done",
        "case",
        "esac",
        "in",
        "function",
        "mkdir",
        "rmdir",
        "touch",
        "cp",
        "mv",
        "rm",
        "chmod",
        "chown",
        "head",
        "tail",
        "sort",
        "wc",
        "du",
        "df",
        "id",
        "ps",
        "logcat",
        "getprop",
        "toybox",
        "nc",
        "curl",
        "wget"
    )

    fun isPairing(text: String) = pairing.containsMatchIn(text)
    fun historyEligible(text: String): Boolean = text.isNotBlank() && !text.first().isWhitespace() &&
    text.length <= MAX_COMMAND && text.none { it.isISOControl() } && !isPairing(text) && !sensitive.containsMatchIn(
        text
    )

    fun addHistory(old: List<String>, command: String): List<String> =
    if (!historyEligible(command) || old.lastOrNull() == command) old else (old + command).takeLast(HISTORY_LIMIT)

    fun validate(entry: SavedCommand): SavedCommand {
        val name = entry.name.trim()
        val body = entry.body.trim()
        require(name.isNotEmpty() && name.length <= MAX_NAME && name.none { it.isISOControl() }) { "Enter a name (up to $MAX_NAME characters)." }
        require(body.isNotEmpty() && body.length <= MAX_COMMAND && body.none { it.isISOControl() && it != '\n' && it != '\t' }) { "Enter command text (up to $MAX_COMMAND characters)." }
        require(!isPairing(body) && !sensitive.containsMatchIn(body)) { "Do not save pairing codes, credentials or sensitive commands." }
        if (entry.kind != SavedCommandKind.FAVORITE) require(namePattern.matches(name)) { "Use letters, digits, underscore, dot or hyphen; start with a letter or underscore." }
        if (entry.kind == SavedCommandKind.ALIAS) {
            require(name !in reserved && !name.startsWith("terminal_") && !name.startsWith("__xq")) { "This name is reserved for an existing terminal command." }
            require(
                !File("/system/bin", name).exists() && !File("/system/xbin", name).exists() && !File(
                    "/vendor/bin",
                    name
                ).exists() && !File("/product/bin", name).exists()
            ) { "This name is an installed Android command." }
        }
        if (entry.kind == SavedCommandKind.MACRO) {
            val steps = macroSteps(body)
            require(steps.size in 1..20) { "Enter 1–20 nonempty command lines." }
            require(steps.all { step ->
                    !hasShellComment(step) && !step.endsWith("\\") && !step.endsWith("&") && !step.endsWith(
                        "|"
                    ) && !step.endsWith(";")
            }) {
                "Each macro line must be a complete command, without comments, a trailing operator or continuation."
            }
            require(macroText(steps).length <= MAX_COMMAND) { "Expanded macro exceeds $MAX_COMMAND characters." }
        } else require('\n' !in body) { "Use one command line, or create a macro for multiple steps." }
        return entry.copy(name = name, body = body)
    }

    private fun hasShellComment(line: String): Boolean {
        var quote = '\u0000';
        var escaped = false
        for (c in line) {
            if (escaped) {
                escaped = false; continue
            }
            if (quote != '\'' && c == '\\') {
                escaped = true; continue
            }
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'; continue
            }
            if (c == '\'' || c == '"') quote = c
            else if (c == '#') return true
        }
        return quote != '\u0000' || escaped
    }

    private fun macroSteps(body: String) = body.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
    private fun macroText(steps: List<String>) = steps.joinToString(" && ") { "{ $it; }" }
    fun invocation(entry: SavedCommand): String = when (entry.kind) {
        SavedCommandKind.FAVORITE -> entry.body
        SavedCommandKind.ALIAS -> entry.name
        SavedCommandKind.MACRO -> "@${entry.name}"
    }

    fun expand(input: String, entries: List<SavedCommand>): String {
        if (input.isEmpty() || input.first().isWhitespace()) return input
        if (input.startsWith('@')) {
            val name = input.trimEnd().removePrefix("@")
            val macro = entries.firstOrNull { it.kind == SavedCommandKind.MACRO && it.name == name } ?: return input
            return macroText(macroSteps(macro.body))
        }
        val word = firstWord.find(input)?.value ?: return input
        val alias = entries.firstOrNull { it.kind == SavedCommandKind.ALIAS && it.name == word } ?: return input
        return alias.body + input.substring(word.length)
    }

    private data class Word(val start: Int, val value: String)

    private fun words(input: String): List<Word>? {
        val out = mutableListOf<Word>();
        val value = StringBuilder()
        var start = -1;
        var quote = '\u0000';
        var escaped = false
        for ((i, c) in input.withIndex()) {
            if (c.isISOControl() && c != '\t') return null
            if (escaped) {
                value.append(c); escaped = false; continue
            }
            if (quote != '\'' && c == '\\') {
                if (start < 0) start = i; escaped = true; continue
            }
            if (quote != '\'') {
                if (c == '$' || c == '`') return null
                if (quote == '\u0000' && c in ";|&<>(){}*?[]~#") return null
            }
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000' else value.append(c)
            } else when {
                c == '\'' || c == '"' -> {
                    if (start < 0) start = i; quote = c
                }

                c.isWhitespace() -> {
                    if (start >= 0) {
                        out.add(Word(start, value.toString())); value.setLength(0); start = -1
                    }
                }

                else -> {
                    if (start < 0) start = i; value.append(c)
                }
            }
        }
        if (escaped) return null
        if (start >= 0) out.add(Word(start, value.toString())) else out.add(Word(input.length, ""))
        return out
    }

    private val adb = listOf(
        "devices",
        "connect",
        "disconnect",
        "reconnect",
        "select",
        "connection-mode",
        "shell",
        "logcat",
        "install",
        "install-multiple",
        "uninstall",
        "push",
        "pull",
        "bugreport",
        "reverse",
        "kill-server",
        "version",
        "help",
        "-d",
        "-e",
        "-s"
    )
    private val git = listOf(
        "status",
        "add",
        "commit",
        "log",
        "diff",
        "branch",
        "checkout",
        "switch",
        "remote",
        "config",
        "fetch",
        "pull",
        "push",
        "init",
        "clone",
        "version",
        "help",
        "-C"
    )
    private val xq =
    listOf("help", "tree", "hash", "zip", "unzip", "fetch", "base64", "json", "jq", "http", "sqlite", "convert")
    private val python = listOf("--version", "-m", "-c", "--help")
    private val pip =
    listOf("install", "uninstall", "list", "show", "freeze", "check", "download", "--version", "--help")
    private val options = mapOf(
        "adb devices" to listOf("-l"),
        "adb connection-mode" to listOf("on-demand", "persistent"),
        "adb reverse" to listOf("--list", "--remove", "--remove-all", "--no-rebind", "tcp:"),
        "adb install" to listOf("-r"),
        "adb install-multiple" to listOf("-r"),
        "adb logcat" to listOf("-d", "-c", "-b"),
        "git status" to listOf("--short", "-s"),
        "git add" to listOf("-A", "--all", "-u", "."),
        "git commit" to listOf("-m", "--amend", "--reset-author", "--no-edit", "--allow-empty"),
        "git log" to listOf("--oneline", "-n"),
        "git diff" to listOf("--cached", "--staged", "--stat", "--"),
        "git checkout" to listOf("-b"),
        "git switch" to listOf("-c"),
        "git remote" to listOf("-v", "add"),
        "git config" to listOf("--local"),
        "git push" to listOf("-u", "--set-upstream"),
        "xq hash" to listOf("sha256", "sha512", "sha1", "md5"),
        "xq base64" to listOf("encode", "decode"),
        "xq zip" to listOf("--exclude"),
        "xq http" to listOf("--help", "--headers", "-X", "-o"),
        "xq jq" to listOf("-r", "-c"),
        "xq sqlite" to listOf("--write"),
        "python -m" to listOf("pip", "venv", "http.server", "json.tool"),
        "ls" to listOf("-a", "-l", "-la", "-h"),
        "find" to listOf("-name", "-iname", "-type", "-maxdepth"),
        "pip install" to listOf("--upgrade", "-r", "--no-deps"),
        "venv" to listOf("activate")
    )

    private fun grammar(previous: List<String>, utilities: Boolean): List<String> {
        val cmd = previous.firstOrNull() ?: return emptyList()
        var args = previous.drop(1)
        if (cmd == "adb" && args.firstOrNull() in listOf("-d", "-e", "-s")) {
            val selector = args[0]
            if (selector == "-s" && args.size == 1) return emptyList()
            args = args.drop(if (selector == "-s") 2 else 1)
            if (args.isEmpty()) return (adb.filterNot { it.startsWith('-') } + if (selector == "-d") listOf("usb") else emptyList())
        }
        if (cmd == "git" && args.firstOrNull() == "-C") {
            if (args.size == 1) return emptyList()
            args = args.drop(2)
        }
        if (cmd == "xq" && !utilities) return emptyList()
        if (args.isEmpty()) return when (cmd) {
            "adb" -> adb; "git" -> git; "xq" -> xq; "python", "python3" -> python; "pip", "pip3" -> pip; else -> options[cmd].orEmpty()
        }
        if (cmd == "git" && args.firstOrNull() == "diff" && "--" in args) {
            return emptyList()
        }

        val key = (if (cmd == "python3") "python" else if (cmd == "pip3") "pip" else cmd) + " " + args[0]
        return options[key].orEmpty().filterNot { it in args }
    }

    private fun pathMode(previous: List<String>, utilities: Boolean): Int {
        // 0 = no filesystem suggestions, 1 = files and directories, 2 = directories only.
        val cmd = previous.firstOrNull() ?: return 0
        val a = previous.drop(1)
        return when (cmd) {
            "cd", "rmdir", "mkdir" -> 2
            "ls", "cat", "head", "tail", "wc", "sort", "cp", "mv", "rm", "touch", "chmod", "du", "df", "sh", "terminal_doctor" -> 1
            "find" -> if (a.isEmpty()) 2 else 0
            "grep" -> if (a.any { !it.startsWith('-') }) 1 else 0
            "python", "python3" -> if (a.isEmpty() || a == listOf("-m", "venv")) 1 else 0
            "pip", "pip3" -> if (a.lastOrNull() == "-r") 1 else 0
            "git" -> when {
                a == listOf("-C") || a == listOf("init") -> 2
                a.firstOrNull() == "add" -> 1
                a.firstOrNull() == "diff" && "--" in a -> 1
                a.size >= 3 && a[0] == "-C" && a[2] == "add" -> 0
                else -> 0
            }

            "adb" -> {
                val n = when (a.firstOrNull()) {
                    "-d", "-e" -> 1; "-s" -> 2; else -> 0
                }
                val sub = a.drop(n);
                val values = sub.drop(1).filterNot { it.startsWith('-') }
                when (sub.firstOrNull()) {
                    "push" -> if (values.isEmpty()) 1 else 0; "pull" -> if (values.size == 1) 1 else 0; "install", "install-multiple", "bugreport" -> 1; else -> 0
                }
            }

            "xq" -> if (!utilities) 0 else when (a.firstOrNull()) {
                "tree" -> if (a.size == 1) 2 else 0; "hash" -> if (a.size >= 2) 1 else 0; "zip", "unzip", "json" -> 1; "base64" -> if (a.size >= 2) 1 else 0; else -> 0
            }

            else -> 0
        }
    }

    private fun quoted(path: String): String =
    if (path.matches(Regex("[A-Za-z0-9_./+:-]+"))) path else "'" + path.replace("'", "'\\''") + "'"

    private fun paths(cwd: File?, partial: String, mode: Int): List<String> {
        if (mode == 0 || partial.startsWith('-') || (cwd == null && !partial.startsWith('/'))) return emptyList()
        val prefix = partial.substringBeforeLast('/', "").let { if ('/' in partial) "$it/" else "" }
        val leaf = partial.substringAfterLast('/')
        val directory = if (prefix.startsWith('/')) File(prefix) else File(cwd, prefix.ifEmpty { "." })
        return runCatching {
            Files.newDirectoryStream(directory.toPath()).use { stream ->
                stream.asSequence().take(4096).mapNotNull { path ->
                    val name = path.fileName.toString()
                    if (!name.startsWith(leaf) || (name.startsWith('.') && !leaf.startsWith('.')) || name.any { it.isISOControl() }) null
                    else {
                        val dir = Files.isDirectory(path)
                        if (mode == 2 && !dir) null else ((if (prefix.isEmpty() && name.startsWith('-')) "./" else prefix) + name + if (dir) "/" else "")
                    }
                }.sortedWith(compareBy<String> { !it.endsWith('/') }.thenBy { it }).take(12).map(::quoted).toList()
            }
        }.getOrDefault(emptyList())
    }

    fun suggestions(
        input: String,
        history: List<String>,
        entries: List<SavedCommand>,
        cwd: File?,
        defaults: List<String>,
        utilities: Boolean
    ): List<String> {
        if (input.length > MAX_COMMAND || input.firstOrNull()
            ?.isWhitespace() == true || isPairing(input) || sensitive.containsMatchIn(input)
        ) return emptyList()
        val candidates = linkedSetOf<String>()
        val tokens = words(input)
        if (tokens != null) {
            val last = tokens.last();
            val previous = tokens.dropLast(1).map { it.value };
            val prefix = input.substring(0, last.start)
            if (previous.isNotEmpty()) {
                grammar(previous, utilities).filter { it.startsWith(last.value) }
                .forEach { candidates.add(prefix + it) }
                paths(cwd, last.value, pathMode(previous, utilities)).forEach { candidates.add(prefix + it) }
            }
        }
        (entries.map(::invocation) + history.asReversed() + defaults).filter { it.startsWith(input) }
        .forEach { candidates.add(it) }
        return candidates.asSequence().filter { it != input && !isPairing(it) && !sensitive.containsMatchIn(it) }
        .take(12).toList()
    }
}
