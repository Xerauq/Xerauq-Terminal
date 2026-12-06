package com.xerauq.xerauqterminal

internal object SimpleTerminal {
    internal data class Note(val title: String, val detail: String)
    internal data class Block(
        val note: Note,
        val raw: String,
        val displayRaw: String = raw,
        val detailsToggle: Boolean = false
    )

    private data class Rule(val pattern: Regex, val note: Note)

    private fun rule(pattern: String, title: String, detail: String) =
    Rule(Regex(pattern, RegexOption.IGNORE_CASE), Note(title, detail))

    private val prompt = Regex("^(/.*?) [\\$#](?: (.*))?$")
    private val log =
    Regex("^(?:(?:\\d{4}-)?\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+\\d+\\s+\\d+\\s+([VDIWEFA])\\s+|([VDIWEFA])/)")
    private val datedLog =
    Regex("""^(?:\d{4}-)?\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+\s+(\d+)\s+\d+\s+([VDIWEFA])\s+([^:]+):\s*(.*)$""")
    private val briefLog = Regex("""^([VDIWEFA])/([^(:]+)\s*(?:\(\s*(\d+)\s*\))?\s*:\s*(.*)$""")

    private data class LogSource(val tag: String, val pid: String)

    private fun logSource(line: String): LogSource? {
        datedLog.matchEntire(line)?.let { return LogSource(it.groupValues[3].trim(), it.groupValues[1]) }
        briefLog.matchEntire(line)?.let { return LogSource(it.groupValues[2].trim(), it.groupValues[3]) }
        return null
    }

    private fun logOrigin(source: LogSource?): String {
        if (source == null) return "The reporting app is not identified here."
        val reporter = when (source.tag) {
            "AndroidRuntime" -> "Android’s Java/Kotlin runtime"
            "DEBUG" -> "Android’s native crash reporter"
            "libc" -> "Android’s native system library"
            else -> "The reporting component (${source.tag.take(80)})"
        }
        return "$reporter${if (source.pid.isNotEmpty()) " (PID ${source.pid})" else ""} does not by itself identify the affected app."
    }

    private fun explainLogLevel(level: String, source: LogSource?): Note {
        val origin = logOrigin(source)
        return when (level) {
            "E", "F", "A" -> Note(
                "Android error log",
                "$origin If an app closed, run logcat -b crash -d; otherwise run logcat -d. Find Process: (app ID), Cmdline: (tool), and the exception or Abort message: (cause). Compare the app ID with your app’s package name (com.tyron.code means CodeAssist). For plugins, look for the plugin’s package in the trace. If the cause is missing, reproduce the problem and save the new log before changing code."
            )

            "W" -> Note(
                "Android warning log",
                "$origin A warning is not a crash. If something is not working, run logcat -d and look for related errors at the same time. Identify the affected app or plugin before editing code. No fix is indicated by this warning alone."
            )

            else -> Note(
                "Android diagnostic log",
                "$origin This is a status or debugging message, not an error by itself. No fix is needed just because this message appears."
            )
        }
    }

    private val listing = Regex("^[bcdlps-][rwxStTs-]{9}[+.]?\\s+")
    private val detailedListing =
    Regex("^([bcdlps-][rwxStTs-]{9})[+.]?\\s+(\\d+)\\s+(\\S+)\\s+(\\S+)\\s+(\\d+(?:\\.\\d+)?[KMGTPE]?)\\s+(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}(?::\\d{2})?|[A-Za-z]{3}\\s+\\d{1,2}\\s+(?:\\d{2}:\\d{2}|\\d{4}))\\s+(.+)$")
    private val cdTypo = Regex(
        "^(?:/[^:]+/)?(?:sh|bash|mksh):\\s*cd(\\.\\.?):\\s*(?:inaccessible or not found|not found|command not found)(?:\\s.*)?$",
        RegexOption.IGNORE_CASE
    )
    private val gitStatus = Regex("^[ MADRCU?!]{2} .+")
    private val stack = Regex("^\\s*(?:at\\s+\\S+\\(.*\\)|File \\\".*\\\", line \\d+.*|\\.\\.\\. \\d+ more|\\^+)$")
    private val fallback = Note(
        "Other output",
        "This is text from the shell or a command. It is not necessarily an error. If you know which command produced this text, check its options with that tool’s help (for example, ls --help). If no command is visible, scroll up or run the intended command again if it is safe to repeat. Type terminal_help for built-in tools."
    )
    private val data = Note(
        "Command output",
        "These are results or file contents printed by the command, not necessarily errors. Read the original values below."
    )
    private val blank = Note("", "")
    private val whitespace = Regex("\\s+")
    private val dataCommands = setOf("cat", "echo", "printf", "head", "tail", "grep", "sed", "awk")
    private val resultCommands =
    setOf("find", "wc", "sort", "uniq", "df", "du", "ps", "getprop", "id", "whoami", "which", "date", "free")
    private val rules = listOf(
        rule(
            "^Xerauq Terminal — Android local shell$",
            "Welcome",
            "A terminal lets you work with files and tools by typing instructions instead of tapping buttons. Start with ls to see the files in your current folder. Commands run with CodeAssist’s Android permissions."
        ),
        rule(
            "^Type terminal_help for available commands\\.",
            "Need help?",
            "Type terminal_help and tap Run to see the supported commands."
        ),
        rule(
            "^PTY unavailable",
            "Full terminal unavailable",
            "The interactive terminal helper did not start. The app may fall back to a simpler shell. Check the original error and installed plugin build."
        ),
        rule(
            "^Using pipe shell",
            "Limited terminal mode",
            "Commands can still run, but interactive controls and stopping a running command may be limited."
        ),
        rule("^\\[Pipe mode:", "Shell stopped", "The simpler shell had to be stopped. Open a new shell to continue."),
        rule(
            "^\\[Shell exited: 0\\]",
            "Shell closed normally",
            "The shell ended with exit code zero. Open a new shell to continue."
        ),
        rule(
            "^\\[Shell exited: 130\\]",
            "Shell interrupted",
            "Exit code 130 usually means interruption. Open a new shell to continue."
        ),
        rule(
            "^\\[Shell exited:",
            "Shell ended with a nonzero code",
            "The shell reported a nonzero exit code. Read the preceding output for the reason, then open a new shell."
        ),
        rule(
            "^Terminal could not start|^Terminal engine unavailable|^Cannot create terminal session",
            "Could not start terminal",
            "Check that the project folder exists and the plugin is enabled. Read the original error, then try a new shell."
        ),
        rule(
            "^Shell (?:Exited|Closed)\\. Open a new shell",
            "Shell no longer running",
            "Open a new shell to continue. The previous command session has ended."
        ),
        rule(
            "^Capture failed:|^Logcat exited",
            "Log capture failed",
            "Check the exact error and whether Android allows this log buffer to be read. Retry with the appropriate buffer."
        ),
        rule(
            "^Input error:",
            "Could not send input",
            "The shell could not receive the command. Check whether it is still running; reopen it if necessary."
        ),
        rule(
            "^.*(?:Git bridge|ADB bridge|Dependency scanner) unavailable: native library missing",
            "Tool is unavailable",
            "This plugin build is missing its native helper. Install a complete compatible plugin build; typing the command again will not restore the missing library."
        ),
        rule(
            "CPython runtime is not bundled",
            "Python is not installed in this plugin build",
            "Use a compatible build that includes the Python runtime pack. pip also needs that runtime."
        ),
        rule(
            "No saved endpoint|No device selected|no devices/emulators found",
            "No ADB device selected",
            "Open Tools > ADB setup. Enable Android Wireless debugging, pair if needed, and connect to the device's current connection endpoint."
        ),
        rule(
            "device unauthorized|unauthorized device|authentication failed|authentication required|not authorized",
            "Authorization required",
            "Check the device pairing or account credentials for the affected tool. Do not share passwords or pairing codes."
        ),
        rule(
            "device offline",
            "ADB device offline",
            "Confirm Wireless debugging is still enabled and reconnect using the current connection endpoint."
        ),
        rule(
            "INSTALL_FAILED_ALREADY_EXISTS",
            "App already installed",
            "If you intend to update the same app, use an APK signed with the same key and the supported reinstall option (-r)."
        ),
        rule(
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
            "Incompatible app update",
            "The installed app and new APK may use different signing keys. Use the matching signed APK. Uninstalling can delete app data."
        ),
        rule(
            "INSTALL_FAILED_VERSION_DOWNGRADE",
            "Older app version",
            "Use an APK with a compatible version code that is not older than the installed app."
        ),
        rule(
            "INSTALL_FAILED_INSUFFICIENT_STORAGE|No space left on device|disk full",
            "Not enough storage",
            "Run df -h . to check free storage. In CodeAssist, open More (three dots) > Settings > Storage and clear regenerable Build output if needed. Settings > Privacy & Data > Clear caches is another option; downloaded libraries may need to be downloaded again. Do not delete project files or app data to clear caches."
        ),
        rule(
            "INSTALL_FAILED|INSTALL_PARSE_FAILED",
            "Android rejected the APK",
            "Read the specific installation code below. Check APK integrity, signing, Android version and device compatibility as appropriate."
        ),
        rule(
            "Permission denied|Operation not permitted|AccessDeniedException|SecurityException|Read-only file system",
            "Access blocked",
            "Android or the file system refused access. Check the path and the app's allowed permissions. Do not blindly change permissions or try to bypass Android restrictions."
        ),
        rule(
            "No such file or directory|FileNotFoundException|Path not found|APK not found|Project directory (?:is )?unavailable",
            "File or folder not found",
            "Check the exact spelling and current folder with pwd and ls. Use quotes around paths containing spaces."
        ),
        rule(
            "Not a directory|is a directory",
            "Wrong kind of path",
            "The command expected a file or folder of a different kind. Use ls -la to inspect the path."
        ),
        rule(
            "Directory not empty|File exists|already exists",
            "Existing file or folder",
            "Check what already exists with ls -la. Choose a different name or back up the existing item before replacing anything."
        ),
        rule(
            "One of setGitDir or setWorkTree must be called",
            "Git could not find a repository",
            "Git could not find the information it needs to track this project’s changes. Run pwd to see your current folder, then ls -a to look for .git (the hidden entry that identifies a Git project). If your repository is elsewhere, use cd followed by its folder path, then git status. If this project has never used Git and you want to start tracking it, run git init in the intended project folder, then git status. Do not initialize an existing repository again just to fix this message."
        ),
        rule(
            "command not found|inaccessible or not found|: not found$|Unknown tool|No matching commands",
            "Command or tool not found",
            "Check spelling and terminal_help. Android's local shell does not include every desktop Linux command."
        ),
        rule(
            "Unsupported (?:Git|ADB|log|git)|unknown option|unrecognized option|invalid option|illegal option|Usage:|Missing count|Invalid port",
            "Command syntax or option issue",
            "Use the usage text below or the tool's help. Git and ADB in this plugin support a limited command set."
        ),
        rule(
            "syntax error|unexpected token|unterminated|unmatched quote",
            "Command syntax error",
            "Check quotes, brackets, command separators and the exact spelling near the reported location."
        ),
        rule(
            "not a git repository|repository not found|repository .* does not exist|RepositoryNotFoundException",
            "Git repository not found",
            "Check the current folder with pwd. Open the correct repository, or initialize one only if you intend to create a new repository."
        ),
        rule(
            "non-fast-forward|rejected_nonfastforward|rejected non-fast-forward",
            "Git update rejected",
            "The remote has changes your local branch does not include. Fetch and review the differences before integrating them. Avoid force pushing."
        ),
        rule(
            "merge conflict|checkout conflict|CheckoutConflictException|CONFLICT \\(",
            "Git conflict",
            "Git found competing changes. Review git status, compare the affected files and resolve the conflicts before committing."
        ),
        rule(
            "could not resolve host|UnknownHostException|Name or service not known|Temporary failure in name resolution",
            "Network address not found",
            "Check your network and the server name. Verify the address is correct before retrying."
        ),
        rule(
            "Connection refused|Connection reset|timed? out|SocketTimeoutException|Network is unreachable|No route to host",
            "Connection problem",
            "Check the network, destination address, port and whether the service is running. For ADB, check the current Wireless debugging endpoint."
        ),
        rule(
            "SSLHandshakeException|certificate verify failed|PKIX path building failed|certificate expired",
            "Secure connection failed",
            "Check the device clock, server address and trusted certificate configuration. Do not disable certificate verification."
        ),
        rule(
            "OutOfMemoryError|MemoryError|Cannot allocate memory|Java heap space",
            "Memory exhausted",
            "The process could not allocate enough memory. Reduce the workload, close unnecessary processes or review the build's memory settings."
        ),
        rule(
            "Unsupported class file major version|UnsupportedClassVersionError|^Java \\d+ \\(major \\d+\\):",
            "Java bytecode version mismatch",
            "A compiled dependency may require a newer Java or bytecode reader. Check its required Java version and use a dependency or tool version compatible with CodeAssist. Do not delete caches blindly."
        ),
        rule(
            "^Bytecode preflight|^Scanning /|^Reports possible incompatibility",
            "Dependency scan",
            "This read-only scan checks cached JAR files for newer bytecode than the supported threshold. A cached file might not be used in the current build."
        ),
        rule(
            "^Scanned \\d+ JAR\\(s\\);",
            "Dependency scan results",
            "The counts show scanned files, files above the supported bytecode version and unreadable files. Review any listed files; this scan does not guarantee APK compatibility."
        ),
        rule(
            "^Stopped at 2000 JAR limit|Cannot locate CodeAssist dependency cache|Could not read .*\\.jar",
            "Dependency scan incomplete",
            "Use a narrower JAR or directory path or inspect the unreadable file. The scan did not cover every possible dependency."
        ),
        rule(
            "ModuleNotFoundError|ImportError|No module named",
            "Python import failed",
            "Check the module name and whether it is installed in the Python runtime being used. Verify that the package supports Android before installing it."
        ),
        rule(
            "Unresolved reference|cannot find symbol|cannot resolve symbol",
            "Name not recognized by compiler",
            "Check the reported name, imports, dependency availability and whether the referenced declaration exists."
        ),
        rule(
            "targetSdk (?:35|36).*edge-to-edge|edge-to-edge by default",
            "Android screen layout warning",
            "On newer Android versions the app may draw behind system bars. Review window insets and layout handling for the target SDK."
        ),
        rule(
            "Manifest merger failed|manifest-merger.*error",
            "Android manifest conflict",
            "Inspect the manifest merger's specific error and the manifest or dependency it references. Correct the conflicting attributes or declarations."
        ),
        rule(
            "Type mismatch|incompatible types|type inference failed",
            "Incompatible value type",
            "The code uses a value of the wrong type or the compiler cannot determine its type. Inspect the reported source location and expected type."
        ),
        rule(
            "Duplicate class|duplicate entry|already defined",
            "Duplicate code or dependency",
            "Check for duplicate declarations or multiple libraries providing the same class. Review dependencies before removing anything."
        ),
        rule(
            "NoClassDefFoundError|ClassNotFoundException|NoSuchMethodError|AbstractMethodError|UnsatisfiedLinkError",
            "Missing or incompatible runtime component",
            "The runtime could not load a class, method or native library. Check dependency versions, packaging and shrinker rules against the reported name."
        ),
        rule(
            "NullPointerException|AttributeError:.*NoneType",
            "Missing value used by code",
            "The program tried to use a missing value. Inspect the first relevant source location and why that value was not initialized."
        ),
        rule(
            "IndexOutOfBoundsException|IndexError|ArrayIndexOutOfBoundsException",
            "Position outside a list or array",
            "The program requested an element outside the available range. Check the index and collection size in the reported code."
        ),
        rule(
            "ZeroDivisionError|ArithmeticException:.*zero",
            "Division by zero",
            "Check the divisor in the reported code and handle zero before dividing."
        ),
        rule(
            "IllegalArgumentException|ValueError|IllegalStateException|TypeError",
            "Invalid value or program state",
            "Read the exact exception message and first relevant source location. Check the supplied value or required state before retrying."
        ),
        rule(
            "FATAL EXCEPTION|Traceback \\(most recent call last\\)|Caused by:",
            "Program failure details",
            "This is part of a crash report. Read the exception message, cause and first relevant source location to find what failed."
        ),
        rule(
            "BUILD FAILED|FAILURE: Build failed",
            "Build failed",
            "Review the earlier compiler or dependency error, fix the underlying issue and rebuild. The failure summary alone does not identify the cause."
        ),
        rule(
            "BUILD SUCCESSFUL",
            "Build reported success",
            "The build tool reports completion. This does not confirm that the app runs correctly."
        ),
        rule(
            "^On branch |^Switched to branch",
            "Git branch",
            "This is the current named line of development for the repository."
        ),
        rule(
            "^nothing to commit, working tree clean",
            "No pending Git changes",
            "Git reports no changes to commit in the working folder."
        ),
        rule(
            "^Initialized repository in|^Cloning into|^Clone complete",
            "Git repository setup",
            "Git is creating or copying a repository. Check the exact status below to see whether copying has completed."
        ),
        rule(
            "^commit [0-9a-f]{7,40}$|^Author:",
            "Git commit history",
            "A commit records a saved set of changes. The identifier and author help locate that record."
        ),
        rule(
            "^diff --git|^index [0-9a-f]+\\.\\.|^@@ |^--- [ab]/|^\\+\\+\\+ [ab]/",
            "Git file comparison",
            "This identifies the file and line range being compared. Minus lines were removed and plus lines were added."
        ),
        rule(
            "^Paired with ",
            "ADB pairing completed",
            "Now connect using the connection port shown on the main Wireless debugging screen, not the pairing port."
        ),
        rule(
            "^Disconnected$",
            "ADB disconnected",
            "No endpoint is selected. Use ADB setup to connect again if needed."
        ),
        rule(
            "^Embedded wireless ADB|^Embedded ADB|^Enable Developer options|^Open 'Pair device|^Then use the DIFFERENT|^Use ADB setup|^Not the desktop ADB",
            "Wireless ADB instructions",
            "ADB lets you communicate with a device through Android debugging. Follow the connection and pairing instructions below."
        ),
        rule(
            "^List of devices attached",
            "ADB connected devices",
            "The list below identifies connected devices and their states. An empty list means none were listed."
        ),
        rule(
            "^\\S+\\s+(?:device|offline|unauthorized)$",
            "ADB device state",
            "The endpoint and state are shown below. A device state means connected; offline or unauthorized needs attention."
        ),
        rule(
            "^Pushed |^Pulled |^Connected to |^Already connected",
            "ADB operation status",
            "The tool reports a file transfer or connection result. Read the destination or endpoint below."
        ),
        rule(
            "^Success$",
            "Success reported",
            "The program reported success. This message alone does not verify every intended result."
        ),
        rule(
            "^refs/.*: (?:OK|UP_TO_DATE)$",
            "Git update status",
            "The remote update was accepted or already up to date, according to the status shown."
        ),
        rule(
            "^refs/.*: REJECTED",
            "Git update rejected",
            "Review the exact status, remote branch and permissions. Fetch and compare changes before attempting another push."
        ),
        rule(
            "^JGit command subset|^Git is JGit|^JGit \\d|^ADB command subset",
            "Built-in command information",
            "This plugin uses a limited implementation of the tool. Only the documented commands and options are supported."
        ),
        rule(
            "^\\s*(?:git|adb) (?:help|init|clone|status|add|commit|log|diff|branch|checkout|switch|remote|config|fetch|pull|push|pair|connect|devices|logcat|shell|install|uninstall|reconnect|disconnect|-C)\\b",
            "Command reference",
            "This is a supported command example. Words in brackets are optional; uppercase placeholders must be replaced with your own values."
        ),
        rule(
            "^Filesystem\\s+|^Mem(?:Total|Free|Available):|^Swap(?:Total|Free):|^Buffers:|^Cached:",
            "Device resource information",
            "These values describe storage or memory. Available space and available memory are useful when troubleshooting resource errors."
        ),
        rule(
            "^[-=]{3,} beginning of",
            "Android log section",
            "This marks the start of a log buffer, such as crash or system logs."
        ),
        rule(
            "\\bwarning\\b|^w:",
            "Warning reported",
            "The tool flagged a possible issue. It may continue running; read the warning and decide whether the suggested change applies."
        ),
        rule(
            "\\berror\\b|\\bfailed\\b|\\bexception\\b|^e:",
            "Possible error reported",
            "The text appears to describe an error. Read its exact message and the preceding lines; this pattern alone cannot identify the cause or a reliable fix."
        )
    )

    private val commands = mapOf(
        "ls" to "Lists files and folders.",
        "pwd" to "Shows your current folder's full path.",
        "cd" to "Changes the current folder.",
        "cat" to "Prints file contents without editing them.",
        "head" to "Shows the first lines of text.",
        "tail" to "Shows the last lines of text; -f can keep watching for changes.",
        "grep" to "Finds lines matching text or a pattern.",
        "find" to "Searches for files and folders. Some options can delete files or execute commands.",
        "mkdir" to "Creates folders.",
        "touch" to "Creates an empty file if missing or updates its timestamp.",
        "cp" to "Copies files; an existing destination may be overwritten.",
        "mv" to "Moves or renames files; an existing destination may be overwritten.",
        "rm" to "Deletes files or folders, generally without a recycle bin. Verify the exact target first.",
        "rmdir" to "Removes empty folders.",
        "chmod" to "Changes file permissions where Android allows it.",
        "chown" to "Changes file ownership if permitted.",
        "echo" to "Prints the supplied text.",
        "printf" to "Prints formatted text.",
        "sort" to "Sorts text lines.",
        "uniq" to "Filters adjacent repeated lines.",
        "wc" to "Counts lines, words or bytes.",
        "sed" to "Processes text; editing options can change files.",
        "awk" to "Processes text using a small programming language.",
        "df" to "Shows storage capacity and available space.",
        "du" to "Shows how much space files or folders use.",
        "free" to "Shows memory usage if supported.",
        "ps" to "Lists running processes.",
        "top" to "Shows process resource usage; this terminal has limited full-screen support.",
        "kill" to "Sends a signal to a process, potentially stopping it.",
        "getprop" to "Reads Android system properties.",
        "logcat" to "Shows Android diagnostic logs visible to CodeAssist. Without a dump or limit option it may keep running.",
        "terminal_doctor" to "Scans JAR files for potentially incompatible Java bytecode without changing them.",
        "terminal_help" to "Shows the commands and tools supported by this plugin.",
        "exit" to "Closes this shell.",
        "clear" to "Requests that the shell clear its displayed output.",
        "python" to "Runs Python code if the runtime is included. Scripts may read or change files.",
        "python3" to "Runs Python code if the runtime is included. Scripts may read or change files.",
        "pip" to "Manages Python packages if the Python runtime is available.",
        "java" to "Runs Java code if a suitable runtime is available.",
        "gradle" to "Runs Gradle build tasks if available.",
        "gradlew" to "Runs the project's Gradle wrapper if supported.",
        "curl" to "Transfers data over a network; options may upload data or write files.",
        "wget" to "Downloads data if the tool is available.",
        "tar" to "Creates or extracts archives; extraction may overwrite files.",
        "unzip" to "Extracts ZIP files; check the destination for existing files.",
        "zip" to "Creates or updates ZIP archives.",
        "env" to "Displays or sets environment variables for a command.",
        "export" to "Sets variables available to commands started from this shell.",
        "which" to "Looks for an executable in the shell's search path.",
        "id" to "Shows the current user and group identifiers.",
        "whoami" to "Shows the current user name.",
        "sh" to "Starts a shell or runs a shell script. Review scripts before running them.",
        "bash" to "Starts Bash or runs a Bash script if Bash is installed.",
        "source" to "Runs commands from a file inside the current shell, potentially changing its environment.",
        "." to "Runs commands from a file in the current shell.",
        "tee" to "Copies incoming text to the display and files. Without append mode it can overwrite files.",
        "xargs" to "Builds commands from incoming text and executes them. Check the command and targets first.",
        "test" to "Checks a condition and reports success or failure through its exit code.",
        "read" to "Reads input into a shell variable.",
        "date" to "Displays or, with some options and permissions, sets the date and time.",
        "sleep" to "Waits for a specified time.",
        "history" to "Requests shell history if supported; the terminal also keeps its own command history."
    )
    private val git = mapOf(
        "help" to "Shows supported Git commands.",
        "status" to "Shows which version of the project you are working on (the branch), which files have changed, and which files Git is not yet tracking.",
        "init" to "Creates a Git repository.",
        "clone" to "Copies a repository from another location.",
        "add" to "Selects file changes for the next commit.",
        "commit" to "Saves staged changes as a Git commit. Unintended empty commits are prevented unless --allow-empty is specified. The --amend option replaces the latest commit, while --reset-author changes its author to the current committer identity and renews the author timestamp.",
        "log" to "Shows saved commits.",
        "diff" to "Compares file changes across the repository or selected files and directories. The --stat option summarizes changed files, insertions and deletions without displaying the full patch. Use -- PATH to inspect a specific path.",
        "branch" to "Lists or creates branches.",
        "checkout" to "Switches branches and may update working files.",
        "switch" to "Switches branches and may update working files.",
        "remote" to "Lists or adds repository server addresses.",
        "config" to "Reads or changes repository configuration.",
        "fetch" to "Downloads remote changes without merging them.",
        "pull" to "Downloads and integrates remote changes; conflicts are possible.",
        "push" to "Uploads commits to the remote repository.",
        "version" to "Shows the Git implementation version."
    )
    private val adb = mapOf(
        "help" to "Shows supported ADB commands.",
        "devices" to "Lists devices connected through ADB.",
        "pair" to "Opens wireless ADB pairing. Use the pairing code privately in ADB setup.",
        "connect" to "Connects to an Android device's debugging endpoint.",
        "reconnect" to "Reconnects to the saved debugging endpoint.",
        "disconnect" to "Forgets one or all registered wireless endpoints.",
        "shell" to "Runs a command on the connected Android device.",
        "logcat" to "Reads diagnostic logs from the connected device.",
        "install" to "Installs an APK on the connected device.",
        "uninstall" to "Removes an app from the connected device and may delete its data.",
        "push" to "Copies a local file or directory to the connected device.",
        "pull" to "Copies a file or directory from the connected device to a local path."
    )
    private val commandUsage = mapOf(
        "ls" to "Try ls to see names, ls -la to see hidden entries and details, or ls -lh for easier-to-read sizes.",
        "pwd" to "Type pwd and tap Run; no filename is needed.",
        "cd" to "Example: cd plugin (replace plugin with your folder name). Use cd .. to go up one folder; quote names with spaces.",
        "cat" to "Example: cat README.md (replace README.md with your file name). Use quotes around names with spaces.",
        "head" to "Example: head -n 10 README.md shows the first 10 lines.",
        "tail" to "Example: tail -n 10 README.md shows the last 10 lines. Stop a live tail with Ctrl+C.",
        "grep" to "Example: grep \"terminal\" README.md (replace terminal with your search text and README.md with your file name).",
        "find" to "Example: find . -name \"README.md\" (replace README.md with your file name). Searches this folder and its subfolders.",
        "mkdir" to "Example: mkdir notes creates a folder called notes.",
        "touch" to "Example: touch notes.txt creates the file if it does not exist.",
        "cp" to "Example: cp -i README.md README-copy.md copies the file and asks before overwriting.",
        "mv" to "Example: mv -i old.txt new.txt renames a file and asks before overwriting.",
        "rm" to "Example syntax: rm -i filename asks before deleting the named file. Replace filename only with a file you intend to delete.",
        "rmdir" to "Example syntax: rmdir foldername removes that folder only if empty. Check its contents first.",
        "chmod" to "Use ls -l to inspect the permissions first. Syntax: chmod MODE FILE; choose the mode appropriate to that file.",
        "chown" to "Syntax: chown OWNER FILE. Usually restricted on Android; check ls -l first.",
        "echo" to "Example: echo \"Hello\" displays Hello.",
        "printf" to "Example: printf \"%s\\n\" \"Hello\" prints Hello followed by a new line.",
        "sort" to "Example: sort names.txt displays sorted lines without changing the file.",
        "uniq" to "Example: uniq names.txt removes adjacent duplicates from the displayed result, not the file.",
        "wc" to "Example: wc -l README.md counts lines.",
        "sed" to "Example: sed -n \"1,5p\" README.md displays lines 1 through 5.",
        "awk" to "Example: awk '{print $1}' names.txt prints the first field of each line.",
        "df" to "Example: df -h . shows the available storage for the current folder.",
        "du" to "Example: du -sh . estimates disk space used by the current folder and its contents.",
        "free" to "Try free -h to see memory in readable units if supported.",
        "ps" to "Try ps -A to list processes visible to this shell.",
        "top" to "Try top -n 1 for a single update if supported. Stop a live view with Ctrl+C.",
        "kill" to "Syntax: kill PID, where PID is the process number from ps. Only stop a process you intend to stop.",
        "getprop" to "Example: getprop ro.build.version.release shows the Android version.",
        "logcat" to "Try logcat -d to print existing accessible logs and return to the prompt. Stop a live view with Ctrl+C.",
        "terminal_doctor" to "Run terminal_doctor with no arguments for the default scan; see terminal_help for options.",
        "terminal_help" to "Type terminal_help and tap Run; no extra arguments are needed.",
        "exit" to "Type exit and tap Run when you are finished with this shell.",
        "clear" to "Type clear or tap the Clear button to clear the display.",
        "python" to "Try python --version first. To run a script, use python script.py if it is installed.",
        "python3" to "Try python3 --version first. To run a script, use python3 script.py if it is installed.",
        "pip" to "Try pip --version or pip list if available.",
        "java" to "Try java -version first.",
        "gradle" to "Try gradle --version if available.",
        "gradlew" to "Try ./gradlew --version from a project containing the executable wrapper, if supported.",
        "curl" to "Example: curl https://example.com displays a response if curl and networking are available.",
        "wget" to "Example: wget https://example.com downloads a file if available; check the destination first.",
        "tar" to "Example: tar -tf archive.tar lists an archive without extracting it.",
        "unzip" to "Example: unzip -l archive.zip lists its contents without extracting.",
        "zip" to "Example: zip archive.zip README.md adds the named file to an archive; choose a new archive name to avoid modifying an existing one.",
        "env" to "Example: env displays environment variables; avoid sharing them because they may include secrets.",
        "export" to "Example: export MY_SETTING=demo sets a variable for future commands in this shell.",
        "which" to "Example: which ls looks for the ls executable.",
        "id" to "Type id with no arguments to see your account and group IDs.",
        "whoami" to "Type whoami with no arguments to see your current user name.",
        "sh" to "Example: sh script.sh runs a shell script. Read the script first.",
        "bash" to "Example: bash script.sh runs a script if Bash is installed. Read it first.",
        "source" to "Example: source script.sh if supported. Read it first because it changes the current shell.",
        "." to "Example: . ./script.sh runs a script inside the current shell. Read it first.",
        "tee" to "Example: echo \"Hello\" | tee -a notes.txt displays Hello and appends it to the file.",
        "xargs" to "Syntax: xargs COMMAND reads arguments from input. Review the command and input before running it.",
        "test" to "Example: test -f README.md checks whether the file exists. It usually prints nothing; echo $? immediately afterward shows the result (0 means true).",
        "read" to "Example: read NAME waits for input and stores it in NAME. Stop with Ctrl+C if needed.",
        "date" to "Type date with no arguments to display the current date and time.",
        "sleep" to "Example: sleep 2 waits two seconds.",
        "history" to "Try history without arguments if supported, or use the Previous and Next buttons."
    )
    private val gitUsage = mapOf(
        "help" to "Type git help for the supported syntax.",
        "status" to "Run git status inside a Git repository. Use git status --short for a compact list.",
        "init" to "Run git init in the folder you deliberately want to start tracking with Git.",
        "clone" to "Syntax: git clone URL [DIR]. Replace URL with the repository URL and optionally choose a new folder name.",
        "add" to "Example: git add README.md selects that file; git add . selects changes in the current folder. Review git status first.",
        "commit" to "Example: git commit -m \"Describe your changes\" saves staged changes. Use git commit --allow-empty -m \"Message\" to intentionally create an empty commit. Use git commit --amend --no-edit to replace the latest commit while retaining its message and author, or git commit --amend --reset-author --no-edit to also replace the author with the current committer identity. Review git status first. Amending rewrites commit history.",
        "log" to "Try git log -n 5 --oneline for the five most recent commits.",
        "diff" to "Use git diff for unstaged changes or git diff --cached for staged changes. Use git diff --stat for a compact summary. Add -- followed by one or more files or directories to inspect only those paths. Example: git diff -- README.md. Quoted wildcard patterns such as git diff -- '*.kt' select matching paths recursively. Combine --cached or --stat with path filtering as needed.",
        "branch" to "Run git branch to list branches; git branch NAME creates a branch with your chosen name.",
        "checkout" to "Syntax: git checkout BRANCH. Replace BRANCH with an existing branch name; check git status first.",
        "switch" to "Syntax: git switch BRANCH, or git switch -c NAME to create and switch to a new branch. Check git status first.",
        "remote" to "Try git remote -v to see configured repository addresses.",
        "config" to "Example: git config user.name reads the configured name; git config user.name \"Your Name\" changes it in this repository.",
        "fetch" to "Run git fetch origin if origin is your remote; git remote -v lists remotes.",
        "pull" to "Run git pull origin main only if origin and main are the intended remote and branch. Review local changes first.",
        "push" to "Run git push origin main only if origin and main are the intended remote and branch. Review your commits and remote first.",
        "version" to "Run git --version to see the implementation version."
    )
    private val adbUsage = mapOf(
        "help" to "Run adb help for the supported syntax.",
        "devices" to "Run adb devices to list connected devices.",
        "pair" to "Use Tools > ADB setup to enter the wireless pairing endpoint and code.",
        "connect" to "Use adb connect HOST:PORT with the connection address shown in Wireless debugging, not its pairing port.",
        "reconnect" to "Run adb reconnect after configuring the endpoint.",
        "disconnect" to "Run adb disconnect HOST:PORT to forget one wireless endpoint, or adb disconnect to forget all wireless endpoints.",
        "shell" to "Example: adb shell pwd shows the current directory on the connected device.",
        "logcat" to "Use adb logcat -d for existing logs if supported, or the Logcat tool.",
        "install" to "Syntax: adb install FILE.apk. Replace FILE.apk with your actual APK path; only install apps you trust.",
        "uninstall" to "Syntax: adb uninstall PACKAGE. Replace PACKAGE with the exact app ID only if you want to remove the app and potentially its data.",
        "push" to "Syntax: adb push LOCAL REMOTE. Replace both paths with the intended source and destination; check for existing files.",
        "pull" to "Syntax: adb pull REMOTE LOCAL. Replace both paths with the intended source and destination; check for existing files.",
        "select" to "Run adb select HOST:PORT to change the default wireless device.",
        "usb" to "Run adb -d usb to authorize and test a single attached USB ADB device.",
        "install-multiple" to "Syntax: adb install-multiple [-r] BASE.apk SPLIT.apk ... . Install only APKs you trust.",
        "bugreport" to "Syntax: adb bugreport [FILE.zip|DIRECTORY]. The diagnostic ZIP may contain private data.",
        "reverse" to "Reverse forwarding maps a device TCP port to a TCP service on this host. Use adb reverse --list to inspect mappings."
    )
    private val shellSyntax = Regex("[|;&<>`\\n]|\\$\\(")
    private val destructive =
    Regex("(?:^|[\\s;|&])(?:rm|rmdir|dd|mkfs|truncate|shred)(?:\\s|$)|(?:^|\\s)adb\\s+uninstall(?:\\s|$)|(?:^|\\s)find\\b.*(?:-delete|-exec)|(?:^|\\s)git\\s+(?:reset|clean)(?:\\s|$)")

    private fun words(command: String) = command.trim().split(whitespace, limit = 5)
    private fun commandName(command: String) = words(command).firstOrNull().orEmpty().substringAfterLast('/')
    private val crashPipeline =
    Regex("""^(?:/system/bin/)?logcat\s+-b\s+crash\s+-d\s+-s\s+AndroidRuntime:E\s*\|\s*grep\s+-A\s+(\d+)\s+['"]FATAL EXCEPTION['"]\s*\|\s*tail\s+-n\s+(\d+)$""")

    private fun crashPipelineHint(command: String): String? = crashPipeline.matchEntire(command.trim())?.let {
        "Reads saved Android crash errors, keeps each FATAL EXCEPTION and the next ${it.groupValues[1]} lines, then shows the last ${it.groupValues[2]} lines. Older or incomplete crash records may be included. This only reads logs."
    }

    private val crashTail = Regex("""^(?:/system/bin/)?logcat\s+-b\s+crash(?:\s+-d)?\s+-t\s+([1-9]\d*)$""")
    private fun crashTailHint(command: String): String? = crashTail.matchEntire(command.trim())?.let {
        "Shows saved crashes and returns to the prompt. -t ${it.groupValues[1]} requests the latest ${it.groupValues[1]} log entries, not that many crashes. Change ${it.groupValues[1]} to the number of entries you want, or run logcat -b crash -d for all available crash logs."
    }

    private data class LogRequest(
        val buffer: String,
        val dump: Boolean,
        val count: String?,
        val liveCount: Boolean,
        val format: String?,
        val errorsOnly: Boolean
    )

    private fun logRequest(command: String): LogRequest? {
        val parts = command.trim().split(whitespace)
        if (parts.firstOrNull() !in setOf("logcat", "/system/bin/logcat")) return null
        var buffer = "default"
        var dump = false
        var count: String? = null
        var liveCount = false
        var format: String? = null
        var errorsOnly = false
        var i = 1
        while (i < parts.size) {
            when (parts[i]) {
                "-b" -> {
                    if (buffer != "default") return null
                    buffer = parts.getOrNull(++i) ?: return null
                    if (buffer !in setOf("main", "crash", "system", "events", "radio", "all")) return null
                }

                "-d" -> dump = true
                "-t", "-T" -> {
                    if (count != null) return null
                    liveCount = parts[i] == "-T"
                    count =
                    parts.getOrNull(++i)?.takeIf { it.matches(Regex("[1-9][0-9]*")) && it.toIntOrNull() != null }
                    ?: return null
                }

                "-v" -> {
                    if (format != null) return null
                    format = parts.getOrNull(++i)?.takeIf { it == "threadtime" } ?: return null
                }

                "'*:E'", "\"*:E\"" -> errorsOnly = true
                else -> return null
            }
            i++
        }
        return LogRequest(buffer, dump || (count != null && !liveCount), count, liveCount, format, errorsOnly)
    }

    private fun logRequestHint(r: LogRequest): String = buildString {
        append(
            when (r.buffer) {
                "crash" -> "Reads Android crash records (-b crash)."
                "main" -> "Reads Android’s main log (-b main), which contains app and system-component messages."
                "system" -> "Reads Android’s system log (-b system)."
                "events" -> "Reads Android’s recorded system events (-b events)."
                "radio" -> "Reads Android’s radio and telephony log (-b radio)."
                "all" -> "Reads all Android log buffers accessible to this shell (-b all)."
                else -> "Reads Android diagnostic logs visible to CodeAssist."
            }
        )
        if (r.format == "threadtime") append(" -v threadtime shows the time, process ID (PID), thread ID (TID), severity and reporting component.")
        if (r.count != null) {
            append(" ${if (r.liveCount) "-T" else "-t"} ${r.count} starts with the latest ${r.count} log ${if (r.count == "1") "entry" else "entries"}, not that many crashes. One log entry can span several printed lines. Change ${r.count} to the number of entries you want.")
        }
        if (r.errorsOnly) append(" '*:E' shows errors and fatal messages from all visible components, hiding lower-priority messages.")
        if (r.dump) append(if (r.count != null && !r.liveCount) " -t returns to the prompt automatically; -d also requests a one-time read." else " -d shows saved logs and returns to the prompt.")
        else append(" Keeps listening for new messages. Tap Stop (Ctrl+C) to return to the prompt; use -d for a one-time read.")
        append(" Only logs Android permits this shell to read are shown.")
    }

    private val processSearch =
    Regex("""^(?:/system/bin/)?ps\s+-A\s*\|\s*(?:/system/bin/)?grep\s+-(E|F)\s+(['"])([A-Za-z0-9_.:-]+(?:\|[A-Za-z0-9_.:-]+)*)\2$""")

    private fun processSearchHint(command: String): String? = processSearch.matchEntire(command.trim())?.let {
        val mode = it.groupValues[1]
        val pattern = it.groupValues[3]
        val names = pattern.split('|')
        if (mode == "F") "Lists visible running processes (ps -A), then keeps lines containing the exact text $pattern (grep -F). The pipe sends the list to grep. Replace $pattern with the app package name you want to find."
        else "Lists visible running processes (ps -A), then keeps lines matching ${names.joinToString(" or ")} (grep -E). The pipe sends the list to grep; the | inside quotes means OR. Replace $pattern with your app package name or names separated by |. Dots in grep -E match any character; for a literal search try ps -A | grep -F '${names.first()}'."
    }

    private val pidLookup = Regex("""^(?:/system/bin/)?ps\s+-p\s+([1-9]\d*)\s+-o\s+PID,NAME$""")
    private fun pidLookupHint(command: String): String? = pidLookup.matchEntire(command.trim())?.let {
        val pid = it.groupValues[1]
        "Looks up the running process with ID $pid (-p) and shows only its ID and name (-o PID,NAME). Replace $pid with the process ID from a fresh log. If no process is listed, it may have ended or Android may hide it. A process ID can be reused."
    }

    private val processList = Regex("""^(?:/system/bin/)?ps\s+-A(?:\s+-o\s+PID,NAME)?$""")
    private fun processListHint(command: String): String? = if (processList.matches(command.trim()))
    "Lists running processes that Android lets this shell see (-A). ${if (command.contains("PID,NAME")) "-o PID,NAME shows only the process ID and name." else "Use ps -A -o PID,NAME for a shorter list of process IDs and names."} A PID identifies a running process, not a permanently assigned app ID." else null

    private val adbProperties =
    Regex("""^(?:/system/bin/)?getprop\s*\|\s*(?:/system/bin/)?grep\s+-i\s+(?:([A-Za-z0-9_]+)|'([A-Za-z0-9_]+)'|"([A-Za-z0-9_]+)")$""")
    private val androidVersions =
    Regex("""^(?:/system/bin/)?getprop\s+ro\.build\.version\.release\s*;\s*(?:/system/bin/)?getprop\s+ro\.build\.version\.sdk$""")
    private val singleProperty = Regex("""^(?:/system/bin/)?getprop\s+([a-zA-Z0-9_][a-zA-Z0-9_.-]*)$""")
    private val memoryRead =
    Regex("""^(?:/system/bin/)?cat\s+/proc/meminfo(?:\s*\|\s*(?:/system/bin/)?head\s+-n\s+([1-9]\d*))?$""")
    private val folderThenList = Regex("""^(?:/system/bin/)?pwd\s*;\s*(?:/system/bin/)?ls\s+-(?:la|al)$""")
    private val propertyRow = Regex("""^\[([^\]]+)\]:\s*\[(.*)\]$""")
    private val memoryRow = Regex("""^([A-Za-z_]+(?:\([A-Za-z_]+\))?):\s*(\d+)\s+kB$""")
    private val numericVersion = Regex("""^\d+(?:\.\d+)*$""")
    private val totalRow = Regex("""^total\s+\d+(?:\.\d+)?[KMGTPE]?$""", RegexOption.IGNORE_CASE)
    private val findByName =
    Regex("""^(?:/system/bin/)?find\s+([A-Za-z0-9_./][A-Za-z0-9_./-]*)\s+-name\s+(?:'([A-Za-z0-9_.*?+ -]+)'|"([A-Za-z0-9_.*?+ -]+)"|([A-Za-z0-9_.+-]+))(?:\s+-print)?$""")
    private val doctorCommand =
    Regex("""^terminal_doctor(?:\s+(?:'([A-Za-z0-9_./ +()-]+)'|"([A-Za-z0-9_./ +()-]+)"|([A-Za-z0-9_./+-]+)))?$""")
    private val gitStatusCommand = Regex("""^git\s+status(?:\s+(?:--short|-s))?$""")
    private val adbDevicesCommand = Regex("""^adb\s+devices(?:\s+-l)?$""")
    private val doctorHeader = Regex("""^Bytecode preflight \(ASM ([\d.]+) / Java (\d+) ceiling\)$""")
    private val doctorWarning = Regex("""^Java (\d+) \(major (\d+)\): (.+)$""")
    private val doctorClass = Regex("""^\s{2,}([^\r\n]+\.class)\s*$""")
    private val versionedClass = Regex("""^META-INF/versions/(\d+)/(.+\.class)$""")
    private val doctorTotals =
    Regex("""^Scanned (\d+) JAR\(s\); (\d+) above threshold; (\d+) unreadable\. This is not an APK compatibility guarantee\.$""")
    private val adbDeviceRow = Regex("""^(\S+)\s+(device|offline|unauthorized|permission-required|busy)(?:\s+.*)?$""")
    private fun findHint(m: MatchResult): String {
        val root = m.groupValues[1]
        val pattern = m.groupValues.drop(2).first { it.isNotEmpty() }
        return "Searches ${if (root == ".") "your current folder" else root} and its subfolders. -name selects names matching $pattern." +
        (if ('*' in pattern || '?' in pattern) " * matches any number of characters; ? matches one. Quotes let find handle the pattern instead of the shell." else "") +
        " -print displays matching paths (also the default). Replace $pattern with the name or pattern you want, and $root with the starting folder. This search does not change files."
    }

    private fun findResult(line: String, root: String): Note? {
        if (line != root && !line.startsWith(root.trimEnd('/') + "/")) return null
        if (line.endsWith(".stripped.jar") && line.contains("/build/intermediates/")) return Note(
            "Generated build archive found",
            "This JAR (an archive of compiled code or resources) is in generated Android build output. Finding it is not an error. If a build error names this file, inspect it with terminal_doctor followed by its path (use quotes around paths with spaces). If stale build output is the problem, open More > Settings > Storage > Build output > Clear, then rebuild."
        )
        return Note(
            "Matching path found",
            "This path matched your search. It starts at the folder you gave find. Use ls -l followed by the path to see details; quote paths containing spaces. Finding a path does not indicate an error."
        )
    }

    private fun doctorResult(line: String, ceiling: String?, pending: Boolean): Note? {
        val text = line.trim()
        doctorHeader.matchEntire(text)?.let {
            return Note(
                "Dependency scan",
                "Checks compiled Java classes against ASM ${it.groupValues[1]} (a tool that reads compiled code), up to Java ${it.groupValues[2]}. The scan only reads archives; it does not change or delete them."
            )
        }
        if (text.startsWith("Scanning ")) return Note(
            "Scan location",
            "This is the folder or archive being checked. Cached libraries can belong to other projects or older builds."
        )
        if (text == "Reports possible incompatibility, including multi-release entries; cached JARs may not belong to the current build.") return Note(
            "What the scan can tell you",
            "This checks class-file versions, including version-specific copies. A warning does not prove that a library is used by your current project or that your build will fail."
        )
        doctorWarning.matchEntire(text)?.let {
            val java = it.groupValues[1]
            val major = it.groupValues[2]
            val path = it.groupValues[3]
            val archive = if (path.endsWith("/classes.jar") && path.substringBeforeLast('/').endsWith("-exploded"))
            path.substringBeforeLast('/').substringAfterLast('/') + "/classes.jar" else path.substringAfterLast('/')
            return Note(
                "Library above scanner limit",
                "$archive contains a class with Java $java bytecode (class-file version $major)${ceiling?.let { limit -> ", above the scanner’s Java $limit limit" } ?: ""}. Bytecode is compiled code. Check the class entry below and compare this archive with any actual build error before changing dependencies."
            )
        }
        if (pending) doctorClass.matchEntire(line)?.let {
            val entry = it.groupValues[1]
            val version = versionedClass.matchEntire(entry)
            return if (version != null) Note(
                "Version-specific class",
                "This class is in the Java ${version.groupValues[1]} version-specific folder. In a multi-release JAR, Java can select different class versions; this entry alone does not establish the library’s minimum Java version. The Android build tool may still inspect it. This is part of the warning above, not another failed library."
            )
            else Note(
                "Compiled class inside archive",
                "This is an ordinary compiled class in the archive, not another error or a source file to edit. If a build error names this library, check its supported Java versions and the library version selected in your module’s Dependencies."
            )
        }
        doctorTotals.matchEntire(text)?.let {
            val scanned = it.groupValues[1]
            val high = it.groupValues[2]
            val unread = it.groupValues[3]
            val action =
            if (scanned == "0") "No JAR archives were checked. Verify the scan location or run terminal_doctor with the path to a JAR."
            else if (high == "0" && unread == "0") "No bytecode above the scanner limit was found in the archives read. This is not a guarantee of APK compatibility."
            else "If your project builds, no change is needed solely because of this scan. If a build fails with a matching library or class-file error, open More > Modules > select your module > Dependencies and check the selected version. Use a compatible library version or updated build tools. Do not delete libraries or caches just because they appear here."
            return Note(
                "Dependency scan results",
                "$scanned archives checked; $high above the scanner limit; $unread could not be read. $action" + if (unread != "0") " For unreadable files, check the earlier read errors and the affected path." else ""
            )
        }
        if (text.startsWith("Stopped at 2000 JAR limit;")) return Note(
            "Scan limit reached",
            "The scan stopped at 2000 archives. Run terminal_doctor followed by a smaller folder or one JAR path to check the remaining files. The scan was not exhaustive."
        )
        if (text.startsWith("Could not read ")) return Note(
            "Archive could not be read",
            "The scanner could not open this file or read its contents. Check the path and the reason printed below. If a required cached library is damaged, use CodeAssist’s cache controls and resolve the dependency again; do not delete project files."
        )
        return null
    }

    private fun adbDeviceNote(line: String): Note? {
        val m = adbDeviceRow.matchEntire(line) ?: return null
        val endpoint = m.groupValues[1]
        val state = m.groupValues[2]
        val port = endpoint.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 }
        val address =
        if (port != null) " Address: ${endpoint.substringBeforeLast(':')}; port: $port." else " Device identifier: $endpoint."
        val usb = endpoint.startsWith("usb:")
        return when (state) {
            "device" -> Note(
                "ADB device reachable",
                "The ${if (usb) "USB" else "wireless"} device responded to a test command.$address Use adb -s $endpoint shell getprop ro.build.version.release to read its Android version."
            )

            "busy" -> Note(
                "USB device busy",
                "Another terminal operation currently owns this USB connection.$address Wait for that operation to finish before using this device."
            )

            "permission-required" -> Note(
                "USB permission required",
                "Android has not granted USB access.$address Run adb -s $endpoint usb and approve the USB access and target debugging dialogs."
            )

            "offline" -> Note(
                "ADB device offline",
                if (usb) "The USB device did not respond.$address Check the cable, USB host mode and target USB debugging authorization." else "The saved wireless device did not complete the connection test.$address Check Wireless debugging and the current connection address."
            )

            else -> Note(
                "ADB authorization required",
                "The device has not authorized debugging.$address For wireless devices, use Tools > ADB setup; for USB, approve the target debugging dialog."
            )
        }
    }

    private fun specialReadKind(command: String): String? = when {
        findByName.matches(command.trim()) -> "find-name"
        doctorCommand.matches(command.trim()) -> "dependency-doctor"
        gitStatusCommand.matches(command.trim()) -> "git-status"
        adbDevicesCommand.matches(command.trim()) -> "adb-devices"
        adbProperties.matches(command.trim()) -> "adb-properties"
        androidVersions.matches(command.trim()) -> "android-versions"
        memoryRead.matches(command.trim()) -> "memory-info"
        folderThenList.matches(command.trim()) -> "folder-list"
        singleProperty.matches(command.trim()) -> "single-property"
        command.trim() == "getprop" || command.trim() == "/system/bin/getprop" -> "properties"
        else -> null
    }

    private fun specialReadHint(command: String): String? = when (specialReadKind(command)) {
        "find-name" -> findHint(findByName.matchEntire(command.trim())!!)
        "dependency-doctor" -> "Checks JAR libraries (archives of compiled code) for class-file versions newer than the scanner can read. Without a path it scans CodeAssist’s dependency cache. Example: terminal_doctor plugin/libs (replace plugin/libs with your JAR or folder path; quote paths with spaces). The scan does not modify files."
        "git-status" -> "Git tracks project changes. Shows the current branch (line of development), changed files and untracked files. Run inside a Git repository; use git status --short for a compact list. This does not upload or change project files."
        "adb-devices" -> "ADB (Android Debug Bridge) communicates with Android devices. Lists registered wireless endpoints and attached USB ADB devices. Use adb -s SERIAL COMMAND to target a specific device."
        "adb-properties" -> adbProperties.matchEntire(command.trim())!!.groupValues.drop(1).first { it.isNotEmpty() }
        .let { term ->
            "Reads Android system settings (getprop), then uses | to pass them to grep -i, which keeps lines containing $term regardless of letter case." +
            (if (term.equals(
                        "adb",
                        ignoreCase = true
                    )
                ) " ADB means Android Debug Bridge, a tool for connecting to and debugging Android." else "") +
            " Replace $term with another word to search different settings. This only reads settings; it does not change them."
        }

        "android-versions" -> "Shows two values: the Android version (getprop ro.build.version.release), then its API level (getprop ro.build.version.sdk). The semicolon (;) runs the second command after the first. The API level is the number Android uses to identify supported app features."
        "memory-info" -> memoryRead.matchEntire(command.trim())!!.groupValues[1].let { count ->
            "Reads /proc/meminfo, a live report of the device’s RAM (working memory, not file storage)." + if (count.isEmpty()) " Look at MemAvailable to estimate how much memory is available for more work." else " The pipe (|) sends it to head -n $count, which shows the first $count lines. Replace $count with the number of lines you want. Remove | head -n $count to see the whole report."
        }

        "folder-list" -> "Runs two commands in order: pwd shows your current folder; ls -la lists its files and folders, including hidden names (-a) and details (-l). The semicolon (;) separates the commands. Neither command changes your files."
        "single-property" -> "Reads the Android system setting ${singleProperty.matchEntire(command.trim())!!.groupValues[1]}. Example: getprop ro.build.version.release shows your Android version. Replace ro.build.version.release with the exact setting name you want to read. Use getprop to list visible settings."
        "properties" -> "Lists Android system settings visible to this shell. Each line contains a setting name and its current value. Example: getprop ro.build.version.release reads only the Android version."
        else -> null
    }

    private fun propertyNote(key: String, value: String): Note {
        val detail = when (key) {
            "init.svc.adbd" -> if (value == "running") "Android’s ADB service is running. This does not mean a device is connected; run adb devices to check for connections." else "Android reports the ADB service as $value. If you need ADB, check Android’s Developer options and use Tools > ADB setup for wireless pairing."
            "persist.sys.usb.config" -> "Saved USB configuration: $value. This is the USB mode Android normally requests, not proof that a cable or debugger is connected."
            "sys.usb.config" -> "Requested USB functions: $value. ADB in this list means USB debugging is requested."
            "sys.usb.state" -> "Reported active USB functions: $value. If this differs from sys.usb.config, USB may still be switching modes. Use adb devices to check for a connection."
            "ro.adb.secure" -> when (value) {
                "1" -> "ADB authentication is enabled. Connections normally require approval or an authorized key. Keep this protection enabled."; "0" -> "The ADB authentication property is off. This is a security-related setting; it is not a connection test."; else -> "ADB authentication setting: $value. This is not a connection test."
            }

            "sys.usb.adb.disabled", "vendor.sys.usb.adb.disabled" -> when (value) {
                "0" -> "The USB ADB disable flag is off (0). This does not prove a connection exists; use adb devices to check."; "1" -> "The USB ADB disable flag is on (1). If USB debugging is needed, check Android’s Developer options."; else -> "The device reports the USB ADB disable flag as $value. Check Developer options if debugging is not working."
            }

            "ro.build.version.release" -> "Android version: $value. This is the version name shown in Android’s device information."
            "ro.build.version.sdk" -> "API level: $value. Android apps use this number to determine which operating-system features are available. Compare it with your project’s minimum SDK to check compatibility."
            else -> "Android reports $key as $value. This is a system setting, not an error by itself. Use the setting’s exact name with getprop to check it again."
        }
        return Note(
            when (key) {
                "init.svc.adbd" -> "ADB service status"
                "persist.sys.usb.config" -> "Saved USB mode"
                "sys.usb.config" -> "Requested USB mode"
                "sys.usb.state" -> "Current USB mode"
                "ro.adb.secure" -> "ADB connection security"
                "sys.usb.adb.disabled", "vendor.sys.usb.adb.disabled" -> "USB debugging disable flag"
                "ro.build.version.release" -> "Android version"
                "ro.build.version.sdk" -> "Android API level"
                else -> "Android system setting"
            }, detail
        )
    }

    private fun usbPropertyNote(key: String, value: String): Note {
        val note = propertyNote(key, value)
        if (key !in setOf("persist.sys.usb.config", "sys.usb.config", "sys.usb.state")) return note
        val modes = value.split(',').map { it.trim() }
        val meanings = listOfNotNull(
            if ("sec_charging" in modes) "sec_charging is a device-specific charging-mode label." else null,
            if ("adb" in modes) "adb is the debugging function." else null
        )
        return note.copy(detail = (listOf(note.detail) + meanings).joinToString(" "))
    }

    private fun memoryAmount(kib: Long): String = when {
        kib >= 1048576 -> String.format(java.util.Locale.ROOT, "%.2f GiB", kib / 1048576.0)
        kib >= 1024 -> String.format(java.util.Locale.ROOT, "%.2f MiB", kib / 1024.0)
        else -> "$kib KiB"
    }

    private fun explainMemory(line: String): Note? {
        val fields = memoryRow.matchEntire(line)?.groupValues ?: return null
        val key = fields[1]
        val amount = memoryAmount(fields[2].toLongOrNull() ?: return null)
        val (title, meaning) = when (key) {
            "MemTotal" -> "Total usable RAM" to "Memory available to Android after reserved system memory is excluded."
            "MemFree" -> "Completely unused RAM" to "Memory not currently in use. A small amount is normal; Android reuses cached memory when needed."
            "MemAvailable" -> "Estimated available RAM" to "Estimated memory for new work without swapping. If a build runs out of memory, close unused apps and check More > Settings > Build Runtime. For an R8 startup allocation failure, try lowering R8 forked-VM heap one step. This estimate does not guarantee a single allocation will succeed."
            "Buffers" -> "Disk-operation buffers" to "RAM temporarily used to manage storage operations."
            "Cached" -> "Cached file data" to "RAM holding recently accessed files so they open faster; some can be reused when needed."
            "SwapCached" -> "Swap cache" to "Data that is back in RAM but still has a copy in swap (temporary memory backing)."
            "Active" -> "Recently used memory" to "RAM marked active by Android’s memory manager; generally less likely to be reclaimed."
            "Inactive" -> "Less recently used memory" to "RAM marked inactive; generally more eligible for reclaim, but not all is free."
            "Active(anon)" -> "Active program memory" to "Recently used memory not backed by ordinary files, such as app working data."
            "Inactive(anon)" -> "Inactive program memory" to "Less recently used memory not backed by ordinary files; it may be moved to swap when needed."
            "Active(file)" -> "Active file-backed memory" to "Recently used file-backed memory, such as cached file data."
            "Inactive(file)" -> "Inactive file-backed memory" to "Less recently used file-backed memory; some may be reclaimed when needed."
            "SwapTotal" -> "Total swap" to "Configured temporary backing space for memory pages; Android may use compressed RAM for this."
            "SwapFree" -> "Unused swap" to "Swap capacity not currently used. This is not unused physical RAM."
            else -> "Memory field — $key" to "Android reports this memory statistic. It is not an error on its own."
        }
        return Note(title, "$amount. $meaning")
    }

    private fun recognizedReadHint(command: String): String? =
    crashPipelineHint(command) ?: crashTailHint(command) ?: logRequest(command)?.let(::logRequestHint)
    ?: processSearchHint(command) ?: pidLookupHint(command) ?: processListHint(command) ?: specialReadHint(command)

    fun commandHint(command: String): String {
        recognizedReadHint(command)?.let { return it }
        if (command.isBlank()) return "Type a command and tap Run. Try ls to see your files, or terminal_help for more commands."
        val parts = words(command)
        val name = commandName(command)
        val sub = if (name == "git" && parts.getOrNull(1) == "-C") {
            if (command.contains('"') || command.contains('\'')) "" else parts.getOrNull(3).orEmpty()
            .substringBefore(' ')
        } else parts.getOrNull(1).orEmpty().removePrefix("--")
        if (name == "cd.." || name == "cd.") return "There must be a space after cd. Use ${if (name == "cd..") "cd .. to go up one folder" else "cd . to stay in the current folder"}. Tap Run after typing the corrected command."
        val base = when (name) {
            "git" -> git[sub] ?: "Runs a Git command. Use git help to check the supported options."
            "adb" -> adb[sub] ?: "Runs an Android Debug Bridge command. Use adb help to check supported options."
            else -> commands[name]
            ?: "This command is not recognized by Simple Terminal. Type terminal_help to see available tools. For a tool you know is installed, try its --help option to learn the syntax before running it."
        }
        return buildString {
            append(base)
            val usage = when (name) {
                "git" -> gitUsage[sub]
                ?: "Run git help for supported commands. To use a different repository folder: git -C DIRECTORY status (replace DIRECTORY with its actual path)."

                "adb" -> adbUsage[sub] ?: "Run adb help or open Tools > ADB setup."
                else -> commandUsage[name]
            }
            if (usage != null) append(" $usage")
            if (name == "cat" && parts.size == 1) append(" No filename was supplied: cat reads input until it ends. If it is waiting for input, tap End input (Ctrl+D) or Stop (Ctrl+C), then enter cat followed by the filename.")
            val flags = parts.drop(1).filter { it.startsWith("-") && !it.startsWith("--") }.joinToString("")
            if (name == "ls") {
                if ('a' in flags) append(" -a includes hidden names, which usually start with a dot.")
                if ('l' in flags) append(" -l shows file details in a longer format.")
                if ('h' in flags) append(" Requests human-readable sizes.")
            }
            if (name == "rm" && ('r' in flags || 'R' in flags || command.contains("--recursive"))) append(" Includes folder contents recursively.")
            if (name == "rm" && ('f' in flags || command.contains("--force"))) append(" Force mode can suppress confirmation or missing-file errors.")
            if (name == "git" && sub == "add" && parts.getOrNull(2) == ".") append(" The dot selects changes from the current folder.")
            if (shellSyntax.containsMatchIn(command)) append(" Contains shell operators or quoted symbols; additional commands, redirection or file changes may occur. Review the entire command.")
            if (destructive.containsMatchIn(command)) append(" Caution: this may remove or overwrite data. Verify the target and back up important files.")
        }
    }

    fun status(status: String): String = when (status) {
        "PTY" -> "Shell open"; "Pipe shell" -> "Shell open (limited controls)"; "Starting" -> "Opening shell…"; "Exited" -> "Shell ended"; "Closed" -> "Shell closed"; else -> status
    }

    private fun permissionText(bits: String, folder: Boolean): String {
        val allowed = mutableListOf<String>()
        if (bits[0] == 'r') allowed.add(if (folder) "list names" else "read")
        if (bits[1] == 'w') allowed.add(if (folder) "change entries" else "write")
        if (bits[2] in "xst") allowed.add(if (folder) "enter/traverse" else "execute")
        return if (allowed.isEmpty()) "none" else allowed.joinToString(", ")
    }

    private fun explainListing(line: String): Note {
        val fields = detailedListing.matchEntire(line)?.groupValues
        ?: return Note(
            "File details",
            "The first character tells you the entry type (d = folder, - = regular file, l = link). The next nine characters show owner, group and other users’ permissions. The remaining columns depend on ls options; use ls -la for a standard detailed listing."
        )
        val mode = fields[1]
        val folder = mode[0] == 'd'
        val entry = fields[7]
        val type = when (mode[0]) {
            'd' -> "Folder"; '-' -> "File"; 'l' -> "Symbolic link (a pointer to another path)"
            'b' -> "Block device"; 'c' -> "Character device"; 'p' -> "Named pipe"; 's' -> "Socket"; else -> "Entry"
        }
        val identity = when (entry) {
            "." -> " (current folder)"; ".." -> " (parent folder)"; else -> if (entry.startsWith('.')) " (hidden name)" else ""
        }
        val size = fields[5].let { if (it.all(Char::isDigit)) "$it bytes" else it }
        val detail = buildString {
            append("$type: $entry$identity. ")
            append(if (folder) "Reported folder size: $size (not the combined size of its contents; use du -sh to measure those). " else "Reported size: $size. ")
            append("Listed date/time: ${fields[6]} (normally last modification). Owner: ${fields[3]}; group: ${fields[4]}. Link count: ${fields[2]} (file system references, not a file count). ")
            append(
                "Mode allows owner: ${
                    permissionText(
                        mode.substring(1, 4),
                        folder
                    )
                }; group: ${permissionText(mode.substring(4, 7), folder)}; others: ${
                    permissionText(
                        mode.substring(7, 10),
                        folder
                    )
                }. "
            )
            if (mode[3] in "sS") append("Set-user-ID flag is present. ")
            if (mode[6] in "sS") append(if (folder) "New entries normally inherit this folder’s group (setgid). " else "Set-group-ID flag is present. ")
            if (mode[9] in "tT") append("Sticky bit is present (on folders, deletion and renaming are restricted). ")
            append("Android may impose additional access restrictions.")
        }
        return Note("File details", detail)
    }

    private fun classify(raw: String, name: String, sub: String, complex: Boolean, logMode: Boolean): Note {
        if (raw.isBlank()) return blank
        val line = raw.trim()

        if (name in dataCommands &&
            !complex && !line.startsWith("$name:") && !line.startsWith("/system/bin/sh:")
        ) return data
        if (!logMode && !complex && name in setOf("", "terminal_help")) helpNotes[line]?.let { return it }
        cdTypo.matchEntire(line)?.let { typo ->
            val suffix = typo.groupValues[1]
            return Note(
                "Missing space after cd",
                "The shell tried to run cd$suffix as a command instead of cd with a folder name. Type cd $suffix and tap Run. ${if (suffix == "..") "This moves up one folder." else "This stays in the current folder."} A space separates a command from its arguments."
            )
        }
        if (!complex && name == "ls" && listing.containsMatchIn(line)) return explainListing(line)
        if (!complex && name == "ls" && Regex("^total\\s+\\d+(?:\\.\\d+)?[KMGTPE]?$", RegexOption.IGNORE_CASE).matches(
                line
            )
        ) {
            return Note(
                "Storage total",
                "The total (${line.substringAfter(' ')}) describes disk space allocated to the listed entries in the units used by ls. It is not the number of files and does not include the full contents of subfolders. Use du -sh . for the current folder’s total disk usage."
            )
        }
        if (!complex && name == "git" && sub == "status" && gitStatus.matches(raw)) {
            val flags = raw.take(2)
            return when {
                flags == "??" -> Note(
                    "Untracked file",
                    "Git has not started tracking this file. Add it only if it belongs in the repository."
                )

                'U' in flags -> Note("Conflicting file", "Review and resolve the competing changes before committing.")
                else -> Note(
                    "Changed file",
                    "A = added, M = modified, D = deleted. The first position describes selected changes; the second describes working-folder changes."
                )
            }
        }
        if (!complex && name == "git" && sub == "diff" && (raw.startsWith('+') || raw.startsWith('-')) && !raw.startsWith(
                "+++"
            ) && !raw.startsWith("---")
        ) return Note(
            "Changed text",
            "Plus lines are additions; minus lines are removals in the comparison, not commands being executed."
        )
        if (!complex && name == "ls" && !line.startsWith("ls:") && !line.startsWith("/system/bin/sh:") &&
            !line.startsWith("/system/bin/ls:")
        ) return Note(
            "File listing",
            "These are the names or entries that ls displayed. To open a folder, type cd followed by its name (for example, cd plugin). To read a text file, type cat followed by its name (for example, cat README.md). Use ls -la to see which entries are files or folders and include hidden names."
        )
        if (line == "--------- beginning of crash" && (logMode || name == "logcat" || name.isEmpty())) return Note(
            "Saved crash logs",
            "These are earlier recorded crashes, not errors caused by running this command. A limited log may start partway through a report."
        )
        if (line == "--------- beginning of main" && (logMode || name == "logcat" || name.isEmpty())) return Note(
            "Main Android log",
            "This section contains messages from apps and Android components. An error here does not automatically mean an app crashed. Use logcat -b crash -d to check recorded crashes."
        )
        if (line == "--" && (logMode || name == "logcat")) return Note(
            "Log section break",
            "The filter separated non-adjacent log entries. Some lines were not included."
        )
        val logPrefix = log.find(line)
        val level = logPrefix?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        val diagnostic =
        if (logPrefix != null) line.substring(logPrefix.range.last + 1).substringAfter(':').trim() else line
        val source = if (level != null) logSource(line) else null
        if (source?.tag == "perf_hint" && diagnostic == "Session ID too large, must fit 32-bit integer") {
            val identify =
            if (source.pid.isNotEmpty()) " To check which running process has PID ${source.pid}, use ps -p ${source.pid} -o PID,NAME. Replace ${source.pid} with the PID from a fresh log; old process IDs can disappear or be reused." else " Run ps -A to see visible running processes; this message has no process ID."
            return Note(
                "Android performance session ID too large",
                "Android’s performance manager (helps apps run smoothly) received a session number larger than its 32-bit limit. Android logs it and continues at this check. This alone is not a crash or proof of a bug in your project. If everything works, no fix is needed. If you notice lag or crashes, restart the affected app, check for updates, and run logcat -b crash -d for fresh crash details.$identify"
            )
        }
        if (stack.matches(diagnostic)) return Note(
            "Source location",
            "This shows where code was running when a problem occurred, not a separate error. Find the exception above, then look for a line containing your app’s package and a file name with a line number. Open that file and check that line. If only library code is shown, do not edit it blindly."
        )
        rules.firstOrNull { it.pattern.containsMatchIn(diagnostic) }?.let { match ->
            if (level == null) return match.note
            if (match.note.title !in setOf("Possible error reported", "Warning reported")) {
                return match.note.copy(detail = match.note.detail + " " + logOrigin(source) + " Check the affected app ID before changing your own code.")
            }
        }
        if (level != null) return explainLogLevel(level, source)
        if (!complex && name == "pwd" && line.startsWith('/')) return Note(
            "Current folder",
            "You are in $line. This is the starting folder for relative file names. Use ls to see its contents, or cd .. to move to its parent."
        )
        if (!logMode && line.startsWith('/') && !line.contains(' ')) return Note(
            "File or folder path",
            "This is a location in Android's file system. The slashes separate folders; access depends on Android permissions."
        )
        if (!complex && name == "ls") return Note(
            "File listing",
            "These are the names or entries that ls displayed. To open a folder, type cd followed by its name (for example, cd plugin). To read a text file, type cat followed by its name (for example, cat README.md). Use ls -la to see which entries are files or folders and include hidden names."
        )
        if (!complex && name == "pwd") return Note(
            "Current folder",
            "pwd prints the folder in which relative file paths are resolved."
        )
        if (!complex && name == "ps" && (line.startsWith("PID ") || line.startsWith("USER ")) && line.contains("PID")) return Note(
            "Process list columns",
            "PID is the temporary process number. NAME or CMD identifies the running program. The header itself is not a running process."
        )
        if (!complex && name == "ps") return Note(
            "Process search results",
            "Each visible row describes a running process. PID is its current numeric process ID; NAME or CMD is the program name. A search may also list grep itself. Run ps -A -o PID,NAME for a shorter list. Android may hide other apps’ processes."
        )
        if (!complex && name in resultCommands) return data
        return fallback
    }

    private val helpEcho = Regex("^(?:t?erminal_help)[ \\t]+<$")
    private val helpEchoWithoutMarker = Regex("^(?:t?erminal_help)[ \\t]*$")
    private val helpResponse = listOf(
        "Local: ls, cd, pwd, grep, find, cat, shell pipes and redirects",
        "Git: git help",
        "ADB: adb help; use ADB setup for private pairing",
        "Local logs: logcat -b crash -d (no ADB required)",
        "Dependencies: terminal_doctor [JAR_OR_DIRECTORY]",
        "Python: python --version (requires runtime pack)",
        "Type exit to close this shell."
    )
    private val helpNotes = mapOf(
        helpResponse[0] to Note(
            "Available tools — Files and folders",
            "ls — Lists files and folders. Example: ls -la (includes hidden files and details).\n" +
            "cd — Changes folders. Example: cd plugin (replace plugin with your folder name). Use cd .. to go up one folder.\n" +
            "pwd — Shows your current folder. Example: pwd.\n" +
            "grep — Finds matching lines and their numbers with -n. Example: grep -n 'word' README.md (replace word with your search text and README.md with your file name).\n" +
            "find — Finds files in this folder and its subfolders. Example: find . -name 'README.md' (replace README.md with your file name).\n" +
            "cat — Reads a file. Example: cat README.md (replace README.md with your file name).\n" +
            "Pipe (|) — Sends results to another command. Example: ls | grep plugin (replace plugin with your search text).\n" +
            "Redirects — Save results. Example: ls > listing.txt (overwrites) or ls >> listing.txt (appends). Replace listing.txt with your output file name."
        ),
        helpResponse[1] to Note(
            "Available tools — Git (change tracking)",
            "Tracks file changes. Try git status in a Git project, or git help for more commands."
        ),
        helpResponse[2] to Note(
            "Available tools — ADB (Android debugging)",
            "Connects to an Android device. Enable Wireless debugging, pair and connect privately in Tools > ADB setup. Try adb devices to check the connection or adb help for commands."
        ),
        helpResponse[3] to Note(
            "Available tools — Local logs (troubleshooting)",
            "Shows app crash messages. Try logcat -b crash -d. No ADB connection needed; only accessible logs are shown."
        ),
        helpResponse[4] to Note(
            "Available tools — Dependency checks",
            "Checks libraries for Java version problems. Try terminal_doctor or terminal_doctor plugin/libs (replace plugin/libs with your JAR file or folder path). The scan does not change files."
        ),
        helpResponse[5] to Note(
            "Available tools — Python",
            "Runs scripts with the optional runtime installed. Try python --version to check, or python script.py (replace script.py with your script file name)."
        ),
        helpResponse[6] to Note(
            "Available tools — Close the shell",
            "Type exit to close this shell. Open a new shell to continue."
        )
    )

    internal data class EchoSelection(val anchor: String = "", val offsets: Set<Int> = emptySet()) {
        fun forOutput(output: String): Set<Int> = if (output.startsWith(anchor)) offsets else emptySet()

        fun toggle(output: String, reference: String, offset: Int, raw: String): EchoSelection {
            val end = offset + raw.length
            if (offset < 0 || end > reference.length || end > output.length ||
                !reference.regionMatches(offset, raw, 0, raw.length) ||
                !output.regionMatches(0, reference, 0, end)
            ) return this
            val valid = forOutput(output)
            val next = if (offset in valid) valid - offset else valid + offset
            if (next.isEmpty()) return EchoSelection()
            val prefixLength = maxOf(if (valid.isEmpty()) 0 else anchor.length, end)
            return EchoSelection(output.substring(0, prefixLength), next)
        }
    }

    private fun helpEchoEnd(output: String, line: String, end: Int): Int? {
        var responseStart = end
        if (!helpEcho.matches(line.trimEnd())) {
            if (!helpEchoWithoutMarker.matches(line)) return null
            val markerEnd = output.indexOf('\n', end)
            if (markerEnd < 0 || output.substring(end, markerEnd).trim() != "<") return null
            responseStart = markerEnd + 1
        }
        var next = responseStart
        for (expected in helpResponse) {
            val newline = output.indexOf('\n', next)
            val stop = if (newline < 0) output.length else newline
            if (output.substring(next, stop).removeSuffix("\r") != expected) return null
            next = if (newline < 0) stop else stop + 1
        }
        return responseStart
    }

    private val runtimeLine =
    Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+)\s+(\d+)\s+\d+\s+[EF]\s+AndroidRuntime:\s*(.*)$""")
    private val runtimeProcess = Regex("""^Process: ([^,]+), PID: (\d+)$""")
    private val runtimeException = Regex("""^(?:Caused by:\s*)?([\w.$]*(?:Exception|Error|Throwable))(?::\s*(.*))?$""")

    private data class CrashRecord(
        val end: Int, val pid: String, val time: String, val process: String,
        val thread: String, val exception: String, val message: String, val frames: List<String>, val partial: Boolean
    )

    private fun readCrash(output: String, start: Int): CrashRecord? {
        fun endOf(at: Int) = output.indexOf('\n', at).let { if (it < 0) output.length else it + 1 }
        fun matchAt(at: Int) = if (at >= output.length) null else runtimeLine.matchEntire(
            output.substring(at, endOf(at)).trimEnd('\r', '\n')
        )

        val first = matchAt(start) ?: return null
        val initial = first.groupValues[3]
        val fatal = initial.startsWith("FATAL EXCEPTION:")
        if (!fatal && !stack.matches(initial)) return null
        val pid = first.groupValues[2]
        val time = first.groupValues[1]
        val thread = if (fatal) initial.substringAfter(':').trim() else ""
        var at = start
        var process = ""
        var exception = ""
        var message = ""
        val frames = ArrayList<String>()
        while (at < output.length) {
            val line = matchAt(at) ?: break
            if (line.groupValues[2] != pid || (at != start && line.groupValues[3].startsWith("FATAL EXCEPTION:"))) break
            val text = line.groupValues[3]
            val proc = runtimeProcess.matchEntire(text)
            val error = runtimeException.matchEntire(text)
            when {
                at == start && fatal -> Unit
                proc != null && proc.groupValues[2] == pid -> process = proc.groupValues[1]
                error != null -> {
                    exception = error.groupValues[1]; message = error.groupValues[2]
                }

                stack.matches(text) -> frames.add(text)
                text.startsWith("Suppressed:") -> Unit
                text.startsWith("Caused by:") -> break
                else -> break
            }
            at = endOf(at)
        }
        return CrashRecord(at, pid, time, process, thread, exception, message, frames, !fatal || exception.isEmpty())
    }

    private fun crashNote(records: List<CrashRecord>): Note {
        val r = records.first()
        val app = when (r.process) {
            "com.tyron.code" -> "CodeAssist"; "" -> "An unidentified app"; else -> r.process
        }
        val count = if (records.size == 1) "" else " (${records.size} crash records)"
        val thread =
        if (r.thread == "main") " on its main thread" else if (r.thread.isNotEmpty()) " on thread ${r.thread}" else ""
        val where = when {
            r.frames.any { it.contains("dev.ide.ui.screens.countdown.") } -> " The trace points to the countdown screen."
            else -> ""
        }
        val heading: String
        val detail: String
        if (r.partial) {
            heading = "Incomplete crash log"
            val drawing = if (where.isEmpty() && r.frames.any {
                    it.contains("androidx.compose.ui.") && it.contains(
                        "draw",
                        ignoreCase = true
                    )
            }) " The trace shows screen drawing code, but does not establish the cause." else where
            detail =
            "Only part of a crash report is available (PID ${r.pid}).$drawing The original error is missing. Try logcat -b crash -d without grep or tail. If it is still missing, the older lines may no longer be available."
        } else if (r.exception.endsWith("IllegalArgumentException") && r.message.contains("ending radius must be > 0") && r.frames.any {
                it.contains(
                    "RadialGradient"
                )
        }) {
            heading = "Crash — Invalid drawing size$count"
            detail =
            "$app crashed$thread because a circular color gradient had an invalid radius.$where If this is your code, search for RadialGradient or radialGradient and make sure its radius is greater than zero before drawing. Skip drawing until the layout has a valid size. If you are using CodeAssist, update it and retry the same screen."
        } else if (r.exception.endsWith("AbstractMethodError") && r.message.contains("LifecycleEventObserver.onStateChanged")) {
            heading = "Crash — Missing lifecycle method$count"
            val plugin =
            if (r.message.contains("com.xerauq.xerauqcodingagent.")) " The affected class belongs to Xerauq Coding Agent." else ""
            detail =
            "$app crashed$thread because a required app-state callback is missing at runtime.$plugin Try updating the affected plugin or app and reopening it. If you are building the plugin, search your code for LifecycleEventObserver and onStateChanged (called when an app changes state). Check that the callback is implemented and the AndroidX Lifecycle version matches the host. If it fails only with R8 (the code optimizer) enabled, check that its keep rules preserve onStateChanged. Rebuild and test. Lines starting with at show where code ran; Suppressed is extra diagnostic context, not another crash."
        } else {
            heading = "Crash — ${r.exception.substringAfterLast('.')} $count".trim()
            val diagnosis = rules.firstOrNull {
                it.pattern.containsMatchIn("${r.exception}: ${r.message}") && it.note.title !in setOf(
                    "Possible error reported",
                    "Warning reported"
                )
            }?.note
            detail = "$app crashed$thread. ${
                r.message.take(250).ifEmpty { r.exception.substringAfterLast('.') }
            }. ${diagnosis?.detail ?: "Reopen the affected app and repeat the action. If it crashes again, read the first exception and search your project for the named class or method. Use the fresh log to narrow down the cause before editing code."}"
        }
        val times =
        if (records.size > 1) " Recorded from ${r.time} to ${records.last().time}." else " Recorded ${r.time}."
        return Note(heading, "$detail$times Tap the details below to view the original log.")
    }

    private fun crashSignature(r: CrashRecord) = listOf(r.process, r.thread, r.exception, r.message) + r.frames
    private fun crashBlock(output: String, offset: Int): Block? {
        val first = readCrash(output, offset) ?: return null
        val records = arrayListOf(first)
        var end = first.end
        while (!first.partial && first.process.isNotEmpty() && end < output.length) {
            val nextStart =
            if (output.startsWith("--\n", end)) end + 3 else if (output.startsWith("--\r\n", end)) end + 4 else end
            val next = readCrash(output, nextStart) ?: break
            if (next.partial || next.pid == records.last().pid || crashSignature(first) != crashSignature(next)) break
            records.add(next)
            end = next.end
        }
        val raw = output.substring(offset, end)
        return Block(
            crashNote(records),
            raw,
            "Show original crash log (${raw.lineSequence().count { it.isNotEmpty() }} lines)\n",
            true
        )
    }

    private val nativeLine =
    Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d+)\s+(\d+)\s+\d+\s+[EF]\s+(libc|DEBUG)\s*:\s*(.*)$""")
    private val fatalSignal = Regex("""^Fatal signal (\d+) \((SIG[A-Z0-9]+)\).*\bpid (\d+) \(([^)]+)\).*$""")
    private val debugSignal = Regex("""^signal (\d+) \((SIG[A-Z0-9]+)\).*""")
    private val nativePid = Regex("""^pid: (\d+),.*""")
    private val nativeFrame = Regex("""^#\d+\s+pc\s+[0-9a-fA-F]+\s+.+$""")
    private val nativeRegister = Regex("""^(?:x\d+|r\d+|lr|sp|pc|esr|pst|vg)\s+[0-9a-fA-F]{8,}(?:\s+.*)?$""")
    private val nativeFrameCount = Regex("""^\d+ total frames$""")
    private val nativeMetadata =
    Regex("""^(?:Build fingerprint:|Kernel Release:|Revision:|ABI:|Processor:|Timestamp:|Process uptime:|uid:|esr:|tagged_addr_ctrl:|pac_enabled_keys:|Note: To display stack pointer information|pbtombstone --display-sp)""")
    private val mmapBytes = Regex("""\bmmap\([^,]*,\s*(\d+)\s*,""")
    private val r8Version = Regex("""(?:^|\s)com\.android\.tools\.r8\.R8\s+--version(?:\s|$)""")

    private data class NativeCrash(
        val end: Int,
        val time: String,
        val pid: String,
        val program: String,
        val signal: String,
        val command: String,
        val abort: String,
        val hasReport: Boolean,
        val missingHeader: Boolean = false
    )

    private fun readNativeCrash(output: String, start: Int): NativeCrash? {
        fun endOf(at: Int) = output.indexOf('\n', at).let { if (it < 0) output.length else it + 1 }
        fun matchAt(at: Int) = if (at >= output.length) null else nativeLine.matchEntire(
            output.substring(at, endOf(at)).trimEnd('\r', '\n')
        )

        val first = matchAt(start) ?: return null
        val signalLine = if (first.groupValues[3] == "libc") fatalSignal.matchEntire(first.groupValues[4]) else null
        fun isHeader(m: MatchResult) = m.groupValues[3] == "DEBUG" && m.groupValues[4].startsWith("*** *** ***")
        fun isExecutable(m: MatchResult) = m.groupValues[3] == "DEBUG" && m.groupValues[4].startsWith("Executable: /")
        fun isReportFragment(m: MatchResult): Boolean {
            if (m.groupValues[3] != "DEBUG") return false
            val text = m.groupValues[4]
            return isExecutable(m) || text.startsWith("Cmdline: ") || nativePid.matches(text) ||
            text.startsWith("Abort message: ") || debugSignal.matches(text) || text == "backtrace:" ||
            nativeFrame.matches(text) || nativeRegister.matches(text) || nativeFrameCount.matches(text) ||
            nativeMetadata.containsMatchIn(text)
        }
        if (signalLine == null && !isHeader(first) && !isReportFragment(first)) return null
        val time = first.groupValues[1]
        val initialPid = signalLine?.groupValues?.get(3).orEmpty()
        val initialProgram = signalLine?.groupValues?.get(4).orEmpty()
        val initialSignal = signalLine?.groupValues?.get(2).orEmpty()
        val reportStart = if (signalLine != null) endOf(start) else start
        fun signalOnly() = NativeCrash(reportStart, time, initialPid, initialProgram, initialSignal, "", "", false)
        val header = matchAt(reportStart) ?: return if (signalLine != null) signalOnly() else null
        val missingHeader = !isHeader(header)
        if (missingHeader && !isReportFragment(header)) return if (signalLine != null) signalOnly() else null
        val debuggerPid = header.groupValues[2]
        var at = if (missingHeader) reportStart else endOf(reportStart)
        var targetPid = ""
        var targetName = ""
        var executable = ""
        var command = ""
        var abort = ""
        var signal = ""
        while (at < output.length) {
            val row = matchAt(at) ?: break
            if (row.groupValues[3] != "DEBUG" || row.groupValues[2] != debuggerPid || isHeader(row) ||
                (at != reportStart && isExecutable(row) && executable.isNotEmpty())
            ) break
            val text = row.groupValues[4]
            when {
                text.startsWith("Executable: ") -> executable = text.substringAfter(": ")
                text.startsWith("Cmdline: ") -> command = text.substringAfter(": ")
                text.startsWith("Abort message: ") -> abort = text.substringAfter(": ").removeSurrounding("'")
                nativePid.matches(text) -> {
                    targetPid = nativePid.matchEntire(text)!!.groupValues[1]
                    targetName = text.substringAfter(">>> ", "").substringBefore(" <<<").trim()
                }

                debugSignal.matches(text) -> signal = debugSignal.matchEntire(text)!!.groupValues[2]
            }
            at = endOf(at)
        }

        if (signalLine != null && (targetPid != initialPid || (signal.isNotEmpty() && signal != initialSignal))) return signalOnly()
        val program = executable.ifEmpty { targetName.ifEmpty { command.substringBefore(' ') } }.substringAfterLast('/')
        .ifEmpty { initialProgram }
        return NativeCrash(
            at, time, targetPid, program,
            signal.ifEmpty { initialSignal }, command, abort, true, missingHeader
        )
    }

    private fun nativeSignature(r: NativeCrash) = listOf(r.program, r.signal, r.command, r.abort)
    private fun nativeCrashBlock(output: String, offset: Int): Block? {
        val first = readNativeCrash(output, offset) ?: return null
        val records = arrayListOf(first)
        var end = first.end
        while (first.hasReport && first.abort.isNotEmpty() && first.pid.isNotEmpty() && end < output.length) {
            val next = readNativeCrash(output, end) ?: break
            if (!next.hasReport || next.pid.isEmpty() || records.any { it.pid == next.pid && it.time == next.time } ||
                nativeSignature(first) != nativeSignature(next)) break
            records.add(next)
            end = next.end
        }
        val count = if (records.size > 1) " (${records.size} reports)" else ""
        val r8 = r8Version.containsMatchIn(first.command)
        val memory = first.abort.contains("Out of memory", ignoreCase = true)
        val mapped = mmapBytes.find(first.abort)?.groupValues?.get(1)?.toLongOrNull()
        val size =
        mapped?.let { if (it % 1073741824L == 0L && it > 0) "${it / 1073741824L} GiB" else if (it % 1048576L == 0L && it > 0) "${it / 1048576L} MiB" else "$it bytes" }
        val codeAssistR8 =
        r8 && Regex("""/(?:data/user/\d+|data/user_de/\d+|data/data)/com\.tyron\.code/""").containsMatchIn(first.command)
        val note = when {
            codeAssistR8 && memory && size != null -> Note(
                "Build tool — Memory allocation failed$count",
                "CodeAssist’s R8 (the tool that shrinks and optimizes Android apps) could not start its version check because Android could not reserve $size of memory. This is a build-tool startup failure, not a source-code error or proof that storage is full.\n" +
                "Try rebuilding first if this is an old log or you have already changed the memory setting. If a fresh build fails, open More (three dots) > Settings > Build Runtime. Keep R8 execution on Forked VM and lower R8 forked-VM heap one step (a smaller JVM heap means a smaller memory limit). Reopen the project and rebuild.\n" +
                "Still failing? Try Low memory mode > On, reopen the project and retry. Save the new crash log if it continues. Clearing storage caches is not a fix for this memory reservation failure."
            )

            r8 && memory && size != null -> Note(
                "Build tool — Memory allocation failed$count",
                "R8 (the tool that shrinks and optimizes Android apps) could not start its version check because Android could not reserve $size of memory. This is a build-tool startup failure, not a source-code error or proof that storage is full. Close other apps and retry. If it repeats, check the affected tool’s memory settings and try a smaller JVM heap. The log does not identify CodeAssist as the owner of this R8 process."
            )

            memory -> Note(
                "Native crash — Memory allocation failed$count",
            "${first.program.ifEmpty { "A native program" }} could not allocate${size?.let { " or reserve $it of" } ?: ""} memory. Try closing other apps and restarting the affected program. If it repeats, check the affected tool’s memory settings and reduce its workload. Capture a fresh log to check whether the same allocation is failing.")

            first.abort.isNotEmpty() -> Note(
                "Native crash$count",
                "${first.program.ifEmpty { "A native program" }} stopped${if (first.signal.isNotEmpty()) " (${first.signal})" else ""}. Reported reason: ${
                    first.abort.take(
                        300
                    )
                }. Restart the affected app and repeat the action. Check for updates and compare a fresh log with this one to see whether the same failure returns."
            )

            else -> Note(
                "Incomplete native crash log",
                "${first.program.ifEmpty { "An unidentified native program" }} has a partial crash report${if (first.signal.isNotEmpty()) " (${first.signal})" else ""}. The exact cause is not available here. Run logcat -b crash -d and look for Cmdline: (which tool or app stopped) and Abort message: (why). If these are missing, reproduce the problem and save the new crash log. Do not change code until you know which program failed."
            )
        }
        val times =
        if (records.size > 1) " Recorded from ${first.time} to ${records.last().time}." else " Recorded ${first.time}."
        val raw = output.substring(offset, end)
        val partial =
        if (records.any { it.missingHeader }) " A report starts partway through; run logcat -b crash -d if you need the earlier lines." else ""
        return Block(
            note.copy(detail = note.detail + partial + times),
            raw,
            "Show original crash log (${raw.lineSequence().count { it.isNotEmpty() }} lines)\n",
            true
        )
    }

    fun explain(output: String, logMode: Boolean = false): List<Block> {
        if (output.isEmpty()) return emptyList()
        val result = ArrayList<Block>()
        var current: Note? = null
        val raw = StringBuilder()
        var name = ""
        var sub = ""
        var complex = false
        var processQuery: String? = null
        var processHadOutput = false
        var pidQuery: String? = null
        var liveCrashLog = false
        var readKind: String? = null
        var propertyKey: String? = null
        var valueIndex = 0
        var folderRead = false
        var findRoot: String? = null
        var doctorCeiling: String? = null
        var doctorPending = false
        var specialHadOutput = false
        var adbHeaderSeen = false
        fun resetSpecial(command: String) {
            readKind = specialReadKind(command)
            propertyKey = singleProperty.matchEntire(command.trim())?.groupValues?.get(1)
            valueIndex = 0
            folderRead = false
            findRoot = findByName.matchEntire(command.trim())?.groupValues?.get(1)
            doctorCeiling = null
            doctorPending = false
            specialHadOutput = false
            adbHeaderSeen = false
        }

        fun contextualNote(line: String): Note? {
            val text = line.trim()
            if (text.isEmpty()) {
                if (readKind == "android-versions" && valueIndex < 2) {
                    val field = if (valueIndex++ == 0) "Android version" else "Android API level"
                    return Note(
                        "$field not reported",
                        "This command returned an empty value. Try getprop ${if (valueIndex == 1) "ro.build.version.release" else "ro.build.version.sdk"} separately to check it."
                    )
                }
                return null
            }
            return when (readKind) {
                "find-name" -> findRoot?.let { findResult(line, it) }
                "dependency-doctor" -> {
                    doctorHeader.matchEntire(text)?.let { doctorCeiling = it.groupValues[2] }
                    val note = doctorResult(line, doctorCeiling, doctorPending)
                    doctorPending = doctorWarning.matches(text)
                    note
                }

                "adb-devices" -> if (text == "List of devices attached") {
                    adbHeaderSeen = true
                    Note(
                        "ADB device check",
                        "This plugin checks its saved wireless endpoint (network address and port). The next line shows whether it responded. If no device is listed, use Tools > ADB setup to pair and connect."
                    )
                } else adbDeviceNote(text)

                "git-status" -> if (text == "git: One of setGitDir or setWorkTree must be called.") Note(
                    "Git could not find a repository",
                    "Git could not locate a repository from this folder. Run pwd, then ls -a to look for .git (the hidden Git entry). If the repository is elsewhere, use cd followed by its actual folder path and try git status again. Only if this is a new project you deliberately want to track, run git init in that folder, then git status. This does not upload anything."
                ) else classify(line, "git", "status", false, logMode)

                "adb-properties", "properties" -> propertyRow.matchEntire(text)
                ?.let { usbPropertyNote(it.groupValues[1], it.groupValues[2]) }

                "android-versions" -> {
                    when {
                        valueIndex == 0 && numericVersion.matches(text) -> {
                            valueIndex = 1
                            propertyNote("ro.build.version.release", text)
                        }

                        valueIndex == 1 && text.all(Char::isDigit) -> {
                            valueIndex = 2
                            propertyNote("ro.build.version.sdk", text)
                        }

                        else -> {
                            valueIndex = 2
                            null
                        }
                    }
                }

                "single-property" -> if (valueIndex == 0 && !text.startsWith("getprop:") && !text.startsWith("/system/bin/") && !text.startsWith(
                        "Permission denied",
                        ignoreCase = true
                    )
                ) {
                    valueIndex = 1; usbPropertyNote(propertyKey.orEmpty(), text)
                } else null

                "memory-info" -> explainMemory(text)
                "folder-list" -> if (!folderRead && text.startsWith('/') && !text.startsWith("/system/bin/sh:") && !text.startsWith(
                        "/system/bin/pwd:"
                    ) && !text.startsWith("/system/bin/ls:")
                ) {
                    folderRead = true; classify(line, "pwd", "", false, logMode)
                } else if (folderRead || totalRow.matches(text) || listing.containsMatchIn(text)) {
                    classify(line, "ls", "", false, logMode)
                } else null

                else -> null
            }
        }

        val classified = HashMap<String, Note>()
        fun flush() {
            current?.let { result.add(Block(it, raw.toString())) }; raw.setLength(0)
        }

        var offset = 0
        while (offset < output.length) {
            val end = output.indexOf('\n', offset).let { if (it == -1) output.length else it + 1 }
            val full = output.substring(offset, end)
            val line = full.removeSuffix("\n").removeSuffix("\r")
            val pipelineHint = if (!logMode && name !in dataCommands && !complex) recognizedReadHint(line) else null
            if (pipelineHint != null && end < output.length) {
                fun endOf(at: Int) = output.indexOf('\n', at).let { if (it < 0) output.length else it + 1 }
                fun lineAt(at: Int) = output.substring(at, endOf(at)).trimEnd('\r', '\n')
                fun validLog(at: Int): Boolean {
                    if (at >= output.length) return false
                    val next = lineAt(at).trim()
                    return log.find(next) != null || next.startsWith("--------- beginning of ") || next.startsWith("--------- switch to ")
                }

                val command = line.trim()
                var echoEnd = endOf(end)
                val echo = lineAt(end).trim()
                var marker = echo.endsWith("<")
                val clipped = echo.removeSuffix("<").trimEnd()
                if (!marker && echoEnd < output.length && lineAt(echoEnd).trim() == "<") {
                    marker = true
                    echoEnd = endOf(echoEnd)
                }
                val search = processSearch.matchEntire(command)
                val special = specialReadKind(command)
                val repeatedPrompt =
                special != null && prompt.matchEntire(lineAt(end))?.groupValues?.get(2)?.trim() == command
                val isLog = commandName(command) == "logcat"
                fun validFollowing(at: Int): Boolean {
                    if (at >= output.length) return false
                    val next = lineAt(at)
                    if (special != null) return when (special) {
                        "find-name" -> findResult(
                            next,
                            findByName.matchEntire(command)!!.groupValues[1]
                        ) != null || next.startsWith("find:")

                        "dependency-doctor" -> doctorHeader.matches(next.trim()) || next.startsWith("terminal_doctor:")
                        "git-status" -> next.startsWith("git:") || next.startsWith("On branch ") || next == "nothing to commit, working tree clean" || gitStatus.matches(
                            next
                        )

                        "adb-devices" -> next == "List of devices attached" || next.startsWith("adb:")
                        "adb-properties", "properties" -> propertyRow.matches(next.trim())
                        "android-versions" -> numericVersion.matches(next.trim())
                        "single-property" -> false // require paired echo; any text could be a property value
                        "memory-info" -> memoryRow.matches(next.trim())
                        "folder-list" -> next.startsWith('/') && !next.startsWith("/system/bin/sh:") && !prompt.matches(
                            next
                        )

                        else -> false
                    }
                    return if (isLog) validLog(at) else prompt.matches(next) ||
                    Regex("""^\s*(?:\S+\s+\d+\s+.*|\d+\s+\S.*|PID\s+NAME|USER\s+PID\s+.*)$""").matches(next)
                }

                val redraw = marker && clipped.isNotEmpty() && command.endsWith(clipped) &&
                (validFollowing(echoEnd) || (echoEnd == output.length && output.endsWith('\n')) ||
                    (echoEnd < output.length && (prompt.matches(lineAt(echoEnd)) || lineAt(echoEnd).isBlank())))
                val standalone = validFollowing(end)
                if (redraw || standalone || repeatedPrompt) {
                    flush(); current = null
                    name = commandName(command); sub = words(command).getOrNull(1).orEmpty(); complex =
                    false; classified.clear()
                    resetSpecial(command)
                    processQuery = search?.groupValues?.get(3)
                    pidQuery = pidLookup.matchEntire(command)?.groupValues?.get(1)
                    processHadOutput = false
                    liveCrashLog = logRequest(command)?.let { it.buffer == "crash" && !it.dump } == true
                    val detail =
                    if (redraw) "$pipelineHint The shell shortened the displayed command to fit the long prompt; the command text itself was not shortened. Tap the command below to switch between the full and shortened versions." else pipelineHint
                    val stop = if (redraw || repeatedPrompt) echoEnd else end
                    val display = if (redraw || repeatedPrompt) command + "\n" else full
                    val explanation =
                    if (repeatedPrompt && !redraw) "$detail The shell echoed the command twice; tap below to see the original display." else detail
                    result.add(Block(Note("Command entered", explanation), output.substring(offset, stop), display))
                    offset = stop
                    continue
                }
            }
            val crash = if (logMode || name == "logcat" || name.isEmpty())
            crashBlock(output, offset) ?: nativeCrashBlock(output, offset) else null
            if (crash != null) {
                flush(); current = null
                result.add(crash)
                offset += crash.raw.length
                continue
            }
            val recoveredEnd = if (!logMode && name !in dataCommands && !complex &&
                (line.startsWith("erminal_help") || line.startsWith("terminal_help"))
            ) {
                helpEchoEnd(output, line, end)
            } else null
            if (recoveredEnd != null) {
                flush()
                current = null
                name = "terminal_help"
                resetSpecial(name)
                processQuery = null
                pidQuery = null
                liveCrashLog = false
                sub = ""
                complex = false
                classified.clear()
                result.add(
                    Block(
                        Note(
                            "Command entered",
                            commandHint(name) + " The shell shortened the displayed command to fit the long prompt; the complete command ran normally. To see what the shortened version looks like, tap the terminal_help you ran."
                        ),
                        output.substring(offset, recoveredEnd),
                        "terminal_help\n"
                    )
                )
                offset = recoveredEnd
                continue
            }
            val match = if (!logMode) prompt.matchEntire(line) else null
            val note = if (match != null) {
                val command = match.groupValues[2]
                val emptySearch = processQuery != null && !processHadOutput
                val emptyPid = pidQuery?.takeIf { !processHadOutput }
                val emptyFind = readKind == "find-name" && !specialHadOutput
                val emptyAdb = readKind == "adb-devices" && adbHeaderSeen && !specialHadOutput
                name = commandName(command)
                resetSpecial(command)
                sub = words(command).getOrNull(1).orEmpty()
                processQuery = processSearch.matchEntire(command.trim())?.groupValues?.get(3)
                pidQuery = pidLookup.matchEntire(command.trim())?.groupValues?.get(1)
                processHadOutput = false
                liveCrashLog = logRequest(command)?.let { it.buffer == "crash" && !it.dump } == true
                complex =
                shellSyntax.containsMatchIn(command) && processQuery == null && recognizedReadHint(command) == null
                classified.clear()
                if (command.isBlank()) {
                    val folder =
                    "You are in ${match.groupValues[1]}. The $ or # means the shell is ready. Type only the next command, not the prompt."
                    if (emptySearch) Note(
                        "No matching processes — shell ready",
                        "No lines were returned by the process search. Run ps -A without grep to see what Android lets this shell see, then check the app name. A plugin may run inside CodeAssist rather than as a separate process. No match does not prove an app is stopped or missing. $folder"
                    )
                    else if (emptyFind) Note(
                        "No matching paths — shell ready",
                        "The search printed no matching paths or errors. Check your spelling and starting folder with pwd and ls, or try a broader name pattern. $folder"
                    )
                    else if (emptyAdb) Note(
                        "No ADB device selected — shell ready",
                        "No wireless endpoint or attached USB ADB device was listed. Use Tools > ADB setup for wireless pairing or connect a USB debugging target using USB host/OTG. Run adb devices again. $folder"
                    )
                    else if (emptyPid != null) Note(
                        "Process not listed — shell ready",
                        "PID $emptyPid was not listed. The process may have ended, or Android may restrict what this shell can see. Get the PID from a fresh log and retry; old IDs can be reused. $folder"
                    )
                    else Note(
                        "Current folder / command prompt",
                        "You are in ${match.groupValues[1]}. Relative file names start here. The $ or # is the prompt, not part of the command. Type only your next command and tap Run. Try ls to see what is here."
                    )
                } else Note("Command entered", commandHint(command))
            } else if (line == "--------- beginning of crash" && liveCrashLog) {
                Note(
                    "Live crash logs",
                    "This view can include earlier saved crashes and keeps listening for new ones. Tap Stop (Ctrl+C) to return to the prompt. Use the recorded time to tell whether a crash just happened."
                )
            } else contextualNote(line) ?: classified[line] ?: classify(line, name, sub, complex, logMode).also {
                if (classified.size < 1024 && line.length < 512) classified[line] = it
            }
            if (match == null && line.isNotBlank() && (processQuery != null || pidQuery != null) && note.title != "Process list columns") processHadOutput =
            true
            if (match == null && line.isNotBlank() && (readKind == "find-name" || readKind == "adb-devices") && note.title != "ADB device check") specialHadOutput =
            true
            val effective = if (note == blank) current ?: blank else note
            if (effective != current) {
                flush(); current = effective
            }
            raw.append(full)
            offset = end
        }
        flush()
        return result
    }
}
