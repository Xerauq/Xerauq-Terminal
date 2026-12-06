package com.xerauq.xerauqterminal

import android.content.Context
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal object TerminalHost {
    @Volatile var registration: TerminalEnvironment? = null
    private val ids = AtomicInteger()
    private val sessions = mutableListOf<ShellSession>()
    // A tool panel may be destroyed/recreated without unloading the engine. Keep
    // the selected tab with the sessions, not with a particular Compose window.
    // This is process memory only; no connection credentials are persisted.
    private val selectedTabs = mutableMapOf<String, Int>()
    // Tab labels can restart; internal IDs must stay unique for shellrc files.
    private val lastTabNumbers = mutableMapOf<String, Int>()
    private var bridge: ToolBridge? = null
    @Volatile private var appContext: Context? = null
    fun remotePrivateDir(): File = (registration ?: error("Terminal engine is not loaded.")).privateDataDir.toFile()
    internal fun adbContext(): Context? = appContext
    fun attachContext(context: Context) {
        appContext = context.applicationContext
        GitHubAuthentication.initialize(context)
    }
    @Synchronized fun list(project: String) = sessions.filter { it.project == project }

    @Synchronized fun editorSession(id: Int): ShellSession? {
        if (registration?.supportsEditor != true) return null

        return sessions.firstOrNull {
            it.id == id &&
            !it.isRemote &&
            it.running &&
            selectedTabs[it.project] == id
        }
    }
    @Synchronized fun selectedTab(project: String): Int {
        val previous = selectedTabs[project]
        if (previous != null && sessions.any { it.project == project && it.id == previous }) return previous
        val next = sessions.firstOrNull { it.project == project }?.id ?: -1
        if (next == -1) selectedTabs.remove(project) else selectedTabs[project] = next
        return next
    }
    @Synchronized fun selectTab(project: String, id: Int): Int {
        if (sessions.any { it.project == project && it.id == id }) selectedTabs[project] = id
        return selectedTab(project)
    }
    @Synchronized fun traceRemoteView(project: String, event: String) {
        val remote = sessions.filter { it.project == project && it.isRemote }
        if (remote.isNotEmpty()) android.util.Log.i("XerauqRemoteSession",
            "$event selected=${selectedTab(project)} remote=" + remote.joinToString { "${it.id}:${it.remoteLabel}:${it.status}" })
    }
    @Synchronized fun add(project: String, initialCommand: String? = null, remoteRequest: RemoteRequest? = null): ShellSession {
        require(sessions.size < 12) { "Maximum of 12 terminal sessions. Close an existing session first." }
        val reg = registration ?: error("Terminal engine is not loaded.")
        val tabNumber = (lastTabNumbers[project] ?: 0) + 1
        lastTabNumbers[project] = tabNumber
        val session = ShellSession(ids.incrementAndGet(), project, tabNumber, initialCommand, remoteRequest) {
            val env = synchronized(this) {
                check(registration === reg) { "Terminal engine is unloaded." }
                val home = reg.privateDataDir.toFile().apply { mkdirs() }
                val native = resolveTerminalHelper(reg)
                val attempt = if (bridge == null) runCatching { ToolBridge(home) } else null
                val failure = attempt?.exceptionOrNull()
                if (failure != null) android.util.Log.e("XerauqTerminalBridge", "ToolBridge initialization failed", failure)
                val tools = bridge ?: attempt?.getOrNull()?.also { bridge = it }
                val diagnostic = failure?.let { error ->
                    generateSequence(error) { it.cause }.take(5).joinToString(" <- ") {
                        (it.javaClass.name + ": " + (it.message ?: "no message"))
                        .replace(Regex("[\\p{Cntrl}]"), " ").take(400)
                    }
                }
                val pythonExecutable = sequenceOf(
                    runCatching { reg.nativeLibrary("python")?.toFile() }.getOrNull(),
                    runCatching { reg.nativeLibraryDir?.toFile()?.let { File(it, "libpython.so") } }.getOrNull(),
                    installedNativeDir()?.let { File(it, "libpython.so") }
                ).filterNotNull().firstOrNull { it.isFile && it.canExecute() }
                ShellEnvironment(home, native, pythonExecutable,
                    runCatching { reg.nativeLibraryDir?.toFile() }.getOrNull(), tools, diagnostic,
                    resolveExperimentalPty(reg))
            }
            // Runtime extraction may perform substantial disk I/O; do not hold the host monitor.
            env.copy(pythonRuntime = PythonRuntime.prepare(appContext, env.home, env.python))
        }
        sessions.add(session)
        selectedTabs[project] = session.id
        session.start()
        return session
    }
    // Only trust the host registration or Android's installed-package native directory.
    // Never execute files copied into project storage or an app-writable cache.
    @Suppress("DEPRECATION")
    private fun installedNativeDir(): File? = runCatching {
        appContext?.packageManager?.getApplicationInfo("com.xerauq.xerauqterminal", 0)
        ?.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let { File(it) }
    }.getOrNull()
    private fun resolveTerminalHelper(reg: TerminalEnvironment): File? {
        val registered = runCatching { reg.nativeLibrary("terminal")?.toFile() }.getOrNull()
        if (registered?.isFile == true && registered.canExecute()) return registered
        val candidate = runCatching { reg.nativeLibraryDir?.toFile()?.let { File(it, "libterminal.so") } }.getOrNull()
        if (candidate?.isFile == true && candidate.canExecute()) return candidate
        val installed = installedNativeDir()?.let { File(it, "libterminal.so") }
        if (installed?.isFile == true && installed.canExecute()) return installed
        return registered ?: candidate ?: installed
    }
    // This candidate was built on ARM64 with an Android API 30 ELF note.
    // Never execute a project/cache copy; use the same installed paths as the original helper.
    private fun resolveExperimentalPty(reg: TerminalEnvironment): File? {
        if (!TerminalUpgradeFlags.PTY_V2 || android.os.Build.VERSION.SDK_INT < 30 ||
            android.os.Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a" || !android.os.Process.is64Bit()) return null
        return sequenceOf(
            runCatching { reg.nativeLibrary("terminal_v2")?.toFile() }.getOrNull(),
            runCatching { reg.nativeLibraryDir?.toFile()?.let { File(it, "libterminal_v2.so") } }.getOrNull(),
            installedNativeDir()?.let { File(it, "libterminal_v2.so") }
        ).filterNotNull().firstOrNull { it.isFile && it.canExecute() }
    }
    // Does not depend on a running shell or its startup script.
    @Synchronized fun bridgeDiagnostics(): String = buildString {
        appendLine("Bridge diagnostics v2")
        val reg = registration
        appendLine("Host registration available: ${reg != null}")
        if (reg == null) return@buildString
        val dir = runCatching { reg.nativeLibraryDir?.toFile() }
        val native = runCatching { reg.nativeLibrary("terminal")?.toFile() }
        val file = native.getOrNull()
        appendLine("Host native directory: ${dir.getOrNull()?.absolutePath ?: "not registered"}")
        appendLine("Host terminal helper: ${file?.absolutePath ?: "not registered"}")
        appendLine("Helper is a file: ${file?.isFile == true}")
        appendLine("Helper executable: ${file?.canExecute() == true}")
        appendLine("Host ABI: ${android.os.Build.SUPPORTED_ABIS.joinToString()}")
        listOfNotNull(dir.exceptionOrNull(), native.exceptionOrNull()).forEach {
            appendLine("Native lookup exception: ${it.javaClass.name}: ${it.message}")
        }
        val candidate = dir.getOrNull()?.let { File(it, "libterminal.so") }
        appendLine("Helper in host directory: ${candidate?.isFile == true}; executable: ${candidate?.canExecute() == true}")
        val installed = installedNativeDir()?.let { File(it, "libterminal.so") }
        appendLine("Installed APK native helper: ${installed?.absolutePath ?: "not available"}")
        appendLine("Installed helper file: ${installed?.isFile == true}; executable: ${installed?.canExecute() == true}")
        appendLine("Resolved helper: ${runCatching { resolveTerminalHelper(reg)?.absolutePath }.getOrNull() ?: "not available"}")
        appendLine("Experimental PTY enabled: ${TerminalUpgradeFlags.PTY_V2}")
        appendLine("Experimental PTY candidate: ${resolveExperimentalPty(reg)?.absolutePath ?: "disabled, unsupported or unavailable"}")
        val attempt = runCatching { getBridge() }
        appendLine("Java ToolBridge initialized: ${attempt.isSuccess}")
        attempt.exceptionOrNull()?.let { e ->
            generateSequence(e) { it.cause }.take(5).forEach {
                appendLine("Bridge exception: ${it.javaClass.name}: ${it.message}")
            }
        }
    }.trimEnd()
    @Synchronized fun getBridge(): ToolBridge {
        val reg = registration ?: error("Terminal engine is not loaded.")
        return bridge ?: ToolBridge(reg.privateDataDir.toFile().apply { mkdirs() }).also { bridge = it }
    }
    @Synchronized fun remove(session: ShellSession) {
        if (sessions.remove(session)) {
            val remaining = sessions.filter { it.project == session.project }
            if (remaining.isEmpty()) {
                lastTabNumbers.remove(session.project)
                selectedTabs.remove(session.project)
            } else if (selectedTabs[session.project] == session.id) {
                selectedTabs[session.project] = remaining.last().id
            }
            if (session.isRemote) android.util.Log.i("XerauqRemoteSession", "${session.remoteLabel} id=${session.id} explicitly removed")
        }
        session.close()
    }
    @Synchronized fun dispose() {
        GitHubAccountUi.reset()
        GitSshTransport.clear()
        registration = null
        appContext = null
        if (sessions.any { it.isRemote }) android.util.Log.i("XerauqRemoteSession", "Engine disposed; closing owned remote sessions")
        sessions.forEach { it.close() }; sessions.clear()
        lastTabNumbers.clear()
        selectedTabs.clear()
        bridge?.close(); bridge = null
    }
}

internal data class ShellEnvironment(val home: File, val native: File?, val python: File?, val libraries: File?, val bridge: ToolBridge?, val bridgeFailure: String? = null, val experimentalPty: File? = null, val pythonRuntime: PythonRuntime.Result = PythonRuntime.Result()) {
    fun bridgeProblem(): String? = when {
        native == null -> "Neither CodeAssist nor Android returned an installed path for libterminal.so"
        !native.isFile -> "libterminal.so is not accessible at the registered path"
        !native.canExecute() -> "libterminal.so is not executable at the registered path"
        bridge == null -> "Java ToolBridge initialization failed: ${bridgeFailure ?: "no exception detail"}"
        else -> null
    }
    fun bridgeStatus(): List<String> = listOf(
        "Native helper path: ${native?.absolutePath ?: "not registered"}",
        "Native helper file: ${native?.isFile == true}",
        "Native helper executable: ${native?.canExecute() == true}",
        "Java ToolBridge initialized: ${bridge != null}",
        "Bridge initialization exception: ${bridgeFailure ?: "none recorded"}"
    )
}
internal fun isPairingCommand(command: String): Boolean = Regex("""\badb\s+pair\b""").containsMatchIn(command)
internal fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

internal class ShellSession(
    val id: Int,
    val project: String,
    val tabNumber: Int,
    private val initialCommand: String?,
    private val remoteRequest: RemoteRequest? = null,
    private val setup: () -> ShellEnvironment
) {
    private val output = TerminalOutput()
    val isRemote = remoteRequest != null
    val isSftp = remoteRequest?.sftp == true
    val remoteLabel = if (isSftp) "SFTP" else "SSH"
    @Volatile private var remote: RemoteTerminal? = null
    fun forwardingList(): List<RemoteForward> = if (running && !closed) remote?.forwardingList().orEmpty() else emptyList()
    fun addForward(spec: RemoteForward): RemoteForward {
        check(running && !closed && isRemote && !isSftp) { "Select a connected SSH tab." }
        return (remote ?: error("SSH not connected.")).addForward(spec)
    }
    fun removeForward(spec: RemoteForward) {
        check(running && !closed && isRemote && !isSftp) { "Select a connected SSH tab." }
        (remote ?: error("SSH not connected.")).removeForward(spec)
    }
    private val remoteOutputLock = Any()
    @Volatile private var vtScreen: VtScreen? = null
    fun vtFrame(): VtFrame? = vtScreen?.frame()?.let { if (isRemote && it.welcomeAfterClear) it.copy(welcomeAfterClear = false) else it }
    fun sendVtKey(key: String, shift: Boolean = false, alt: Boolean = false, ctrl: Boolean = false) {
        val frame = vtFrame() ?: return
        if (!usingPtyV2) return
        if (TerminalUpgradeFlags.XTERM_INPUT) { VtInput.key(frame, key, shift, alt, ctrl)?.let(::send); return }
        val prefix = if (frame.applicationCursor) "\u001bO" else "\u001b["
        val value = when (key) {
            "Up" -> prefix + "A"; "Down" -> prefix + "B"; "Right" -> prefix + "C"; "Left" -> prefix + "D"
            "Home" -> prefix + "H"; "End" -> prefix + "F"
            "Page Up" -> "\u001b[5~"; "Page Down" -> "\u001b[6~"
            "Insert" -> "\u001b[2~"; "Delete" -> "\u001b[3~"; "Backspace" -> "\u007f"
            "Enter" -> "\r"; "Tab" -> "\t"; "Shift+Tab" -> "\u001b[Z"
            "F1" -> "\u001bOP"; "F2" -> "\u001bOQ"; "F3" -> "\u001bOR"; "F4" -> "\u001bOS"
            "F5" -> "\u001b[15~"; "F6" -> "\u001b[17~"; "F7" -> "\u001b[18~"; "F8" -> "\u001b[19~"
            "F9" -> "\u001b[20~"; "F10" -> "\u001b[21~"; "F11" -> "\u001b[23~"; "F12" -> "\u001b[24~"
            "Ctrl+Z" -> "\u001a"; "Ctrl+U" -> "\u0015"; "Ctrl+W" -> "\u0017"
            else -> return
        }
        send(value)
    }
    fun sendVtPaste(text: String): Boolean {
        if (!TerminalUpgradeFlags.XTERM_INPUT || !usingPtyV2) return false
        val frame = vtFrame() ?: return false
        // A plain multiline shell paste can execute commands without pressing Enter.
        if (!frame.bracketedPaste && text.any { it == '\n' || it == '\r' }) return false
        send(VtInput.paste(frame, text))
        return true
    }
    fun sendVtMouse(button: Int, column: Int, row: Int, release: Boolean, motion: Boolean, modifiers: Int) {
        if (!TerminalUpgradeFlags.XTERM_INPUT || !usingPtyV2) return
        val frame = vtFrame() ?: return
        VtInput.mouse(frame, button, column, row, release, motion, modifiers)?.let { sendBytes(it, markInput = false) }
    }
    fun sendVtFocus(focused: Boolean) {
        if (TerminalUpgradeFlags.XTERM_INPUT && usingPtyV2 && vtFrame()?.focusReporting == true)
        sendBytes((if (focused) "\u001b[I" else "\u001b[O").toByteArray(Charsets.UTF_8), markInput = false)
    }
    @Volatile private var displayStartedAt = System.nanoTime()
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "terminal-input-$id").apply { isDaemon = true } }
    private val lock = Any()
    @Volatile private var process: Process? = null
    // The original command bridge remains on env.native even when this transport is selected.
    @Volatile var usingPtyV2 = false; private set
    private var viewport = PtyViewport(40, 100)
    private val initialViewportMeasured = java.util.concurrent.CountDownLatch(1)
    private var lastResize: PtyViewport? = null
    private var resizeQueued = false

    fun resizeViewport(rows: Int, columns: Int) {
        if (!TerminalUpgradeFlags.PTY_V2) return
        val size = if (TerminalUpgradeFlags.VT_EMULATION)
        PtyViewport(rows.coerceIn(1, 256), columns.coerceIn(1, 512))
        else PtyViewport(rows.coerceIn(1, 65535), columns.coerceIn(1, 65535))
        synchronized(lock) {
            if (closed) return
            viewport = size
            initialViewportMeasured.countDown()
            if (isRemote) {
                if (!isSftp && remote != null && running && viewport != lastResize && !resizeQueued) queueRemoteResizeLocked()
            } else queueResizeLocked()
        }
    }
    private fun queueRemoteResizeLocked() {
        if (closed || resizeQueued || !running || viewport == lastResize) return
        val target = remote ?: return
        resizeQueued = true
        try { io.execute {
                val size = synchronized(lock) { viewport }
                try { if (!closed) { vtScreen?.resize(size.rows, size.columns); target.resize(size) } }
                finally { synchronized(lock) { lastResize = size; resizeQueued = false; queueRemoteResizeLocked() } }
        } } catch (_: java.util.concurrent.RejectedExecutionException) { resizeQueued = false }
    }
    // Coalesce changes from orientation, keyboard visibility and resizing; serialize with input.
    private fun queueResizeLocked() {
        if (!usingPtyV2 || process == null || viewport == lastResize || resizeQueued || closed) return
        val target = process ?: return
        resizeQueued = true
        try {
            io.execute {
                val size = synchronized(lock) {
                    if (closed || process !== target || !usingPtyV2) { resizeQueued = false; null }
                    else viewport
                } ?: return@execute
                var success = false
                try {
                    vtScreen?.resize(size.rows, size.columns)
                    PtyV2Protocol.writeResize(target.outputStream, size); success = true
                }
                catch (e: Exception) { if (!closed && process === target) output.append("\nPTY resize error: ${e.message}\n") }
                finally { synchronized(lock) {
                        resizeQueued = false
                        if (process === target && success) { lastResize = size; queueResizeLocked() }
                } }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { resizeQueued = false }
    }
    private fun verifyPtyCandidate(file: File): Boolean {
        var probe: Process? = null
        return try {
            val p = ProcessBuilder(file.absolutePath, "--version").redirectErrorStream(true).start()
            probe = p
            p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0 &&
            p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readLine() } == PtyV2Protocol.VERSION
        } catch (_: Exception) { false }
        finally { probe?.let { p -> if (p.isAlive) p.destroyForcibly(); runCatching { p.inputStream.close() }; runCatching { p.outputStream.close() } } }
    }
    @Volatile var closed = false; private set
    @Volatile var running = false; private set
    @Volatile var status = "Starting"; private set
    private var liveHistory = emptyList<String>()
    @Synchronized fun rememberCommand(command: String, persist: Boolean = false) {
        if (isRemote || !CommandProductivity.historyEligible(command)) return
        liveHistory = CommandProductivity.addHistory(liveHistory, command)
        if (persist) TerminalHost.adbContext()?.let { context ->
            runCatching { CommandProductivityStore.remember(context, project, command) }
            .onFailure { android.util.Log.w("XerauqTerminal", "Unable to save command history") }
        }
    }
    @Synchronized fun history(): List<String> {
        if (isRemote) return emptyList()
        val profile = TerminalHost.adbContext()?.let { context ->
            runCatching { CommandProductivityStore.profile(context, project) }.getOrNull()
        }
        if (profile?.historyEnabled != true) return liveHistory.toList()
        // Keep recent project history and any commands entered in this live shell
        // before persistence was enabled. Do not duplicate consecutive recalls.
        val stored = profile.history.toSet()
        return (liveHistory.filterNot { it in stored } + profile.history).takeLast(CommandProductivity.HISTORY_LIMIT)
    }
    // The current prompt, not a previous prompt saved for the Clear operation.
    // No shell commands are injected to query the working directory.
    @Volatile private var awaitingInputOutput = false
    fun commandDirectory(): File? {
        if (isRemote || !running || closed || awaitingInputOutput) return null

        val observedPrompt = output.currentCommandPrompt()
        val screen = vtScreen
        val prompt = if (screen != null) {
            screen.commandPrompt(observedPrompt)
        } else {
            observedPrompt
        }

        return prompt?.dropLast(3)?.takeIf { it.startsWith('/') }?.let(::File)?.takeIf { it.isDirectory }
    }
    private val editorCallbacks = linkedMapOf<Any, (String) -> Unit>()

    @Synchronized
    fun attachEditor(owner: Any, callback: (String) -> Unit) {
        editorCallbacks[owner] = callback
    }

    @Synchronized
    fun detachEditor(owner: Any) {
        editorCallbacks.remove(owner)
    }

    fun requestEditorOpen(cwd: File, path: String, cancel: Cancellation) {
        check(!isRemote && running && !closed && !cancel.cancelled) {
            "The local terminal session is unavailable."
        }

        require(path.isNotBlank() && path.none { it.isISOControl() }) {
            "Invalid file path."
        }

        val requested = File(path)
        val file = if (requested.isAbsolute) {
            requested.canonicalFile
        } else {
            File(cwd, path).canonicalFile
        }

        val projectRoot = File(project).canonicalFile

        require(file.toPath().startsWith(projectRoot.toPath())) {
            "The file must be inside the current CodeAssist project."
        }

        require(file.exists()) {
            "File not found: $path"
        }

        require(file.isFile) {
            "The specified path is not a file: $path"
        }

        require(file.canRead()) {
            "Permission denied: $path"
        }

        val editorPath = File(project).toPath()
        .resolve(projectRoot.toPath().relativize(file.toPath()))
        .normalize()
        .toString()

        val task = java.util.concurrent.FutureTask<Unit> {
            check(!closed && running && !cancel.cancelled) {
                "The terminal session is no longer available."
            }

            check(TerminalHost.editorSession(id) === this) {
                "The requesting terminal session is no longer selected."
            }

            val callback = synchronized(this) {
                editorCallbacks.values.lastOrNull()
            } ?: error("The CodeAssist editor is unavailable.")

            callback(editorPath)
        }

        check(android.os.Handler(android.os.Looper.getMainLooper()).post(task)) {
            "Unable to dispatch the editor request."
        }

        try {
            task.get(5, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(false)
            error("The editor request timed out.")
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause ?: e)
        }
    }

    fun snapshot() = output.snapshot()
    fun frame() = output.frame()
    // A display reset is not a shell restart. Never write a synthetic command to stdin.
    fun clear() {
        displayStartedAt = System.nanoTime()
        if (isRemote) { synchronized(remoteOutputLock) { vtScreen?.clearDisplay(); output.clear() }; return }
        val observedPrompt = if (!closed && running) output.promptForVtClear() else null
        val verifiedVtPrompt = vtScreen?.clearDisplay(observedPrompt)
        if (closed || status == "Exited") output.clear() else output.clearToWelcome(verifiedVtPrompt)
    }
    fun isDisplayLoading(): Boolean = !closed && status != "Exited" &&
    (status == "Starting" || System.nanoTime() - displayStartedAt < 600_000_000L)
    private fun startRemote(request: RemoteRequest) {
        val connection = RemoteTerminal(request, project)
        synchronized(lock) { if (closed) { request.wipe(); return }; remote = connection }
        Thread({
                try {
                    if (!request.sftp) initialViewportMeasured.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                    val size = synchronized(lock) { viewport }
                    if (closed) return@Thread
                    if (!request.sftp) { vtScreen = VtScreen(size.rows, size.columns); usingPtyV2 = true }
                    connection.run(size, ready = {
                            synchronized(lock) {
                                if (!closed) {
                                    running = true; status = if (request.sftp) "SFTP connected" else "SSH connected"; lastResize = size
                                    android.util.Log.i("XerauqRemoteSession", "$remoteLabel id=$id connected")
                                    if (!request.sftp) queueRemoteResizeLocked()
                                }
                            }
                        }, output = { chunk ->
                            synchronized(remoteOutputLock) {
                                if (!closed) { output.append(chunk); vtScreen?.append(chunk)?.forEach { sendBytes(it.toByteArray(Charsets.UTF_8), markInput = false) } }
                            }
                    })
                } catch (e: Throwable) { if (!closed) output.append("\nRemote connection error: ${RemoteSyntax.safe(e.message ?: e.javaClass.simpleName)}\n") }
                finally {
                    request.wipe(); connection.close(); running = false; usingPtyV2 = false
                    status = if (closed) "Closed" else "Exited"
                    android.util.Log.i("XerauqRemoteSession", "$remoteLabel id=$id transport ended status=$status")
                    io.shutdownNow()
                }
            }, "terminal-remote-$id").apply { isDaemon = true; start() }
    }
    fun start() {
        remoteRequest?.let { startRemote(it); return }
        Thread({
                try {
                    val env = setup()
                    if (closed) return@Thread
                    val root = File(project)
                    require(root.isDirectory) { "Project directory is unavailable: $project" }
                    val rc = File(env.home, "shellrc-$id").apply { writeText(buildRc(env)) }
                    try {
                        initialCommand?.let { rememberCommand(it, persist = true) }
                        output.showWelcome()
                        env.bridgeProblem()?.let { output.append("\nTerminal bridge diagnostic: $it\nRun terminal_bridge_status for details.\n") }
                        val native = env.native
                        var result = 125
                        var startedAt = System.nanoTime()
                        // Trial is limited to regular shells, not automatic/debug preset sessions.
                        // Once a new shell is started, do not replay commands on another transport.
                        val candidate = env.experimentalPty
                        var v2Started = false
                        if (TerminalUpgradeFlags.PTY_V2 && initialCommand == null && candidate != null && !closed) {
                            if (verifyPtyCandidate(candidate)) {
                                // The UI measures even while the startup shimmer is visible.
                                // Await that first layout off the main thread; a bounded wait
                                // still permits a shell to start if no viewport is attached.
                                if (TerminalUpgradeFlags.VT_EMULATION)
                                initialViewportMeasured.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
                                if (closed) return@Thread
                                val size = synchronized(lock) { viewport }
                                try {
                                    result = runProcess(listOf(candidate.absolutePath, "pty-v2", size.rows.toString(),
                                            size.columns.toString(), "/system/bin/sh", "-i"), root, env, rc, true, size) { v2Started = true }
                                } catch (e: Exception) {
                                    if (!closed) output.append("\nExperimental PTY unavailable: ${e.message}\n")
                                }
                            } else if (!closed) output.append("\nExperimental PTY verification failed; using original PTY.\n")
                        }
                        if (!closed && !v2Started && native != null && native.isFile) {
                            startedAt = System.nanoTime()
                            try { result = runProcess(listOf(native.absolutePath, "pty", "/system/bin/sh", "-i"), root, env, rc, true) }
                            catch (e: Exception) { output.append("\nPTY unavailable: ${e.message}\n") }
                        }
                        if (!closed && !v2Started && (result == 125 || (result in 126..127 && System.nanoTime() - startedAt < 2_000_000_000L))) {
                            output.append("\nUsing pipe shell (job control and Ctrl+C are limited).\n")
                            result = runProcess(listOf("/system/bin/sh", "-i"), root, env, rc, false)
                        }
                        if (!closed) output.append("\n[Shell exited: $result]\n")
                    } finally { rc.delete() }
                } catch (e: Throwable) {
                    if (!closed) output.append("\nTerminal could not start: ${e.message ?: e.javaClass.simpleName}\n")
                } finally {
                    running = false; status = if (closed) "Closed" else "Exited"
                    io.shutdownNow()
                }
            }, "terminal-shell-$id").apply { isDaemon = true; start() }
    }
    private fun runProcess(command: List<String>, cwd: File, env: ShellEnvironment, rc: File, pty: Boolean,
        experimentalSize: PtyViewport? = null, onStarted: () -> Unit = {}): Int {
        val builder = ProcessBuilder(command).directory(cwd).redirectErrorStream(true)
        builder.environment().apply {
            put("HOME", env.home.absolutePath); put("TMPDIR", File(env.home, "tmp").apply { mkdirs() }.absolutePath)
            put("ENV", rc.absolutePath); put("TERM", if (TerminalUpgradeFlags.VT_EMULATION && experimentalSize != null) {
                    if (TerminalUpgradeFlags.XTERM_TERM_PROFILE && TerminalUpgradeFlags.XTERM_INPUT) "xterm-256color" else "vt100"
                } else "dumb"); put("PS1", "\$PWD \$ ")
            put("PATH", "/system/bin:/system/xbin:/vendor/bin:/product/bin")
            if (experimentalSize != null) put("XERAUQ_PTY_VERSION", "2")
        }
        val p = synchronized(lock) {
            if (closed) return 0
            builder.start().also {
                process = it
                usingPtyV2 = experimentalSize != null
                if (TerminalUpgradeFlags.VT_EMULATION && experimentalSize != null) {
                    vtScreen = VtScreen(experimentalSize.rows, experimentalSize.columns).also {
                        it.append("Xerauq Terminal — Android local shell\r\nType terminal_help for available commands.\r\n")
                    }
                }
                lastResize = experimentalSize
                onStarted()
                running = true; status = if (pty) "PTY" else "Pipe shell"
                queueResizeLocked()
            }
        }
        initialCommand?.let { send(it + "\n") }
        try {
            InputStreamReader(p.inputStream, Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                while (!closed) {
                    val n = reader.read(buffer); if (n < 0) break
                    val chunk = String(buffer, 0, n)
                    output.append(chunk)
                    vtScreen?.append(chunk)?.forEach { sendBytes(it.toByteArray(Charsets.UTF_8), markInput = false) }
                    awaitingInputOutput = false
                }
            }
            return p.waitFor()
        } finally {
            synchronized(lock) { if (process === p) { process = null; running = false; usingPtyV2 = false; lastResize = null } }
            runCatching { p.outputStream.close() }; if (p.isAlive) p.destroy()
        }
    }
    private fun buildRc(env: ShellEnvironment): String = buildString {
        appendLine("PS1='\$PWD \$ '")
        appendLine("export PS1")
        appendLine("HISTFILE=/dev/null; export HISTFILE")
        val native = env.native
        if (native != null && native.isFile && native.canExecute() && env.bridge != null) {
            val bridge = "${shellQuote(native.absolutePath)} bridge ${env.bridge.port} ${shellQuote(env.bridge.token)}"
            appendLine("git() { $bridge git \"\$@\"; }")
            appendLine("adb() { $bridge adb \"\$@\"; }")
            appendLine("terminal_doctor() { $bridge doctor \"\$@\"; }")
            if (TerminalHost.registration?.supportsEditor == true) {
                appendLine("open() { $bridge editor-open $id \"\$@\"; }")
            }
            if (TerminalUpgradeFlags.COMMAND_UTILITIES) appendLine("__xq_native_utilities() { $bridge xq \"\$@\"; }")
        } else {
            val reason = env.bridgeProblem() ?: "bridge unavailable"
            appendLine("git() { printf '%s\\n' ${shellQuote("Git bridge unavailable: $reason")} >&2; return 127; }")
            appendLine("adb() { printf '%s\\n' ${shellQuote("ADB bridge unavailable: $reason")} >&2; return 127; }")
            appendLine("terminal_doctor() { printf '%s\\n' ${shellQuote("Dependency scanner unavailable: $reason")} >&2; return 127; }")
            if (TerminalHost.registration?.supportsEditor == true) {
                appendLine("open() { printf '%s\\n' ${shellQuote("Editor bridge unavailable: $reason")} >&2; return 127; }")
            }
            if (TerminalUpgradeFlags.COMMAND_UTILITIES) appendLine("__xq_native_utilities() { printf '%s\\n' ${shellQuote("Xerauq utilities unavailable: $reason")} >&2; return 127; }")
        }
        appendLine("terminal_bridge_status() { printf '%s\\n' ${env.bridgeStatus().joinToString(" ") { shellQuote(it) }}; }")
        PythonRuntime.shellFunctions(env.pythonRuntime).forEach { appendLine(it) }
        if (TerminalUpgradeFlags.COMMAND_UTILITIES) appendLine(AdvancedCommandUtilities.shellFunctions())
        appendLine("terminal_help() { printf '%s\\n' 'Local: ls, cd, pwd, grep, find, cat, shell pipes and redirects' 'Editor: open FILE (CodeAssist plugin only)' 'Git: git help' 'ADB: adb help; use ADB setup for private pairing' 'Local logs: logcat -b crash -d (no ADB required)' 'Dependencies: terminal_doctor [JAR_OR_DIRECTORY]' 'Python: python --version; pip --version' 'Python environments: python -m venv DIRECTORY; venv activate DIRECTORY; deactivate' 'SSH/SFTP: Tools > SSH / SFTP; or ssh USER@HOST / sftp USER@HOST in the terminal input' ${if (TerminalUpgradeFlags.COMMAND_UTILITIES) "'Utilities: xq help' " else ""}'Type exit to close this shell.'; }")
    }
    fun send(text: String) = sendBytes(text.toByteArray(Charsets.UTF_8))
    private fun sendBytes(bytes: ByteArray, markInput: Boolean = true) {
        if (!running || closed) return
        if (markInput) { if (!isRemote) awaitingInputOutput = true; output.markInput() }
        if (isRemote) {
            val target = remote ?: return
            runCatching { io.execute { if (!closed && running) try { target.send(bytes) } catch (e: Exception) { if (!closed) output.append("\nRemote input error: ${RemoteSyntax.safe(e.message ?: e.javaClass.simpleName)}\n") } } }
            return
        }
        val target = synchronized(lock) { process?.let { it to usingPtyV2 } } ?: return
        runCatching { io.execute {
                val (p, framed) = target
                if (closed || process !== p) return@execute
                try {
                    if (framed) PtyV2Protocol.writeInput(p.outputStream, bytes)
                    else { p.outputStream.write(bytes); p.outputStream.flush() }
                }
                catch (e: Exception) { if (!closed && running) output.append("\nInput error: ${e.message}\n") }
        } }
    }
    fun interrupt() {
        if (isRemote) { if (isSftp) { output.append("\n[SFTP disconnected; an interrupted download may leave a partial file.]\n"); close() } else send("\u0003"); return }
        if (status == "PTY") send("\u0003") else {
            output.append("\n[Pipe mode: stopping shell; open a new session to continue.]\n"); close()
        }
    }
    fun close() {
        val p = synchronized(lock) { closed = true; running = false; status = "Closed"; process }
        io.shutdownNow()
        if (isRemote) { val target = remote; Thread({ target?.close() }, "terminal-remote-close-$id").apply { isDaemon = true; start() }; return }
        // Closing the pipe lets the PTY helper hang up the controlling terminal and reap its child.
        Thread({
                runCatching { p?.outputStream?.close() }
                if (p != null && !runCatching { p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) {
                    runCatching { p.destroy() }; runCatching { if (p.isAlive) p.destroyForcibly() }
                }
            }, "terminal-close-$id").apply { isDaemon = true; start() }
    }
}
