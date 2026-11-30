package com.xerauq.xerauqterminal

import com.xerauq.adbcrypto.Spake2Context
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import com.flyfishxu.kadb.shell.AdbShellPacket
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import okio.Path.Companion.toPath
import java.io.File
import java.io.Closeable
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit


internal class AdbCommands(private val home: File) : Closeable {
    private data class Endpoint(val host: String, val port: Int) {
        override fun toString() = if (host.contains(':')) "[$host]:$port" else "$host:$port"
    }

    private val endpointFile = File(home, "adb-last-endpoint.txt")

    @Volatile
    private var endpoint: Endpoint? = runCatching { endpoint(endpointFile.readText().trim()) }.getOrNull()
    private val registryFile = File(home, "adb-known-endpoints.txt")
    private val knownEndpoints = linkedSetOf<Endpoint>().apply {
        runCatching {
            registryFile.readLines()
                .forEach { line -> runCatching { endpoint(line.trim()) }.getOrNull()?.let { add(it) } }
        }
        endpoint?.let { add(it) }
    }
    private val usb = AdbUsbDevices()
    private val reverseClients = ReverseAdbClients()

    @Synchronized
    private fun registeredEndpoints(): List<Endpoint> = knownEndpoints.toList()

    @Synchronized
    private fun saveRegistry() {
        registryFile.writeText(knownEndpoints.joinToString("\n") { it.toString() })
    }

    @Synchronized
    private fun forget(value: Endpoint?) {
        reverseClients.disconnect(value?.toString())
        if (value == null) usb.disconnect()
        if (value == null) knownEndpoints.clear() else knownEndpoints.remove(value)
        saveRegistry()
        if (value == null || endpoint == value) remember(null)
    }

    private val localFile = File(home, "adb-local-endpoint.txt")
    private val pendingLocalFile = File(home, "adb-local-pair-pending.txt")
    private var revision = 0L
    private val modeFile = File(home, "adb-connection-mode.txt")

    @Volatile
    private var persistent = runCatching { modeFile.readText().trim() == "persistent" }.getOrDefault(false)

    @Volatile
    private var disposed = false
    private val transports = PersistentAdbTransport()
    private val maintenance = ScheduledThreadPoolExecutor(2) { runnable ->
        Thread(runnable, "terminal-adb-maintenance").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var maintenanceCancel: Cancellation? = null
    private var maintenanceTask: ScheduledFuture<*>? = null


    @Synchronized
    private fun updateMaintenance() {
        if (disposed || !persistent || endpoint == null) {
            maintenanceTask?.cancel(false); maintenanceTask = null
        } else if (maintenanceTask == null) {
            maintenanceTask = maintenance.scheduleWithFixedDelay({
                if (persistent && !disposed) runCatching { maintainPersistent() }
            }, 15, 15, TimeUnit.SECONDS)
        }
    }

    @Synchronized
    private fun setMode(value: Boolean) {
        check(!disposed) { "ADB client is closed." }
        if (persistent == value) return
        modeFile.writeText(if (value) "persistent" else "on-demand")
        persistent = value
        maintenanceCancel?.cancel()
        transports.select(if (value) endpoint?.toString() else null)
        updateMaintenance()
    }

    @Synchronized
    override fun close() {
        if (disposed) return
        disposed = true
        maintenanceCancel?.cancel()
        updateMaintenance()
        transports.close()
        reverseClients.close()
        usb.close()
        maintenance.shutdownNow()
    }

    @Synchronized
    private fun remember(value: Endpoint?) {
        check(!disposed) { "ADB client is closed." }
        if (value == null) {
            endpointFile.delete()
            localFile.delete()
        } else {
            endpointFile.writeText(value.toString())
            if (knownEndpoints.add(value)) saveRegistry()
            if (AdbAutomation.isLocal(value.host)) localFile.writeText(value.toString()) else localFile.delete()
        }
        pendingLocalFile.delete()
        if (endpoint != value || value == null) {

            maintenanceCancel?.cancel()
            transports.select(if (persistent) value?.toString() else null)
        }
        endpoint = value
        revision++
        updateMaintenance()
    }

    @Synchronized
    private fun selectionRevision() = revision
    private fun knownLocal(e: Endpoint): Boolean = AdbAutomation.isLocal(e.host) ||
            runCatching { localFile.readText().trim() == e.toString() }.getOrDefault(false)

    private fun probe(e: Endpoint, cancel: Cancellation, timeout: Int = 4000): Boolean {
        if (cancel.cancelled) return false
        return runCatching {
            val client = Kadb.create(e.host, e.port, timeout, timeout)
            cancel.onCancel { client.close() }
            client.use { !cancel.cancelled && it.shell("true").exitCode == 0 }
        }.getOrDefault(false) && !cancel.cancelled
    }


    @Synchronized
    private fun recoverLocal(e: Endpoint, cancel: Cancellation): Endpoint? {
        if (cancel.cancelled || endpoint != e) return null
        if (!knownLocal(e)) return null
        if (AdbAutomation.isLocal(e.host) && probe(e, cancel)) {
            if (runCatching {
                    localFile.readText().trim()
                }.getOrNull() != e.toString()) localFile.writeText(e.toString())
            return e
        }
        val service = AdbAutomation.find("Connect", cancel, exclude = e.toString()) ?: return null
        val next = Endpoint(service.host, service.port)
        if (!AdbAutomation.isLocal(next.host) || !probe(next, cancel)) return null
        if (cancel.cancelled || endpoint != e) return null
        reverseClients.disconnect(e.toString())
        knownEndpoints.remove(e)
        remember(next)
        saveRegistry()
        return next
    }


    @Synchronized
    private fun connectPendingLocal(cancel: Cancellation): Endpoint? {
        if (cancel.cancelled || endpoint != null || !pendingLocalFile.isFile) return null
        val service = AdbAutomation.find("Connect", cancel) ?: return null
        val next = Endpoint(service.host, service.port)
        if (!AdbAutomation.isLocal(next.host) || !probe(next, cancel) || cancel.cancelled) return null
        remember(next)
        return next
    }

    @Synchronized
    private fun afterPair(e: Endpoint, expectedRevision: Long, cancel: Cancellation): Endpoint? {
        if (cancel.cancelled || revision != expectedRevision || !AdbAutomation.isLocal(e.host)) return null
        if (endpoint == null) pendingLocalFile.writeText("paired")
        val service = AdbAutomation.find("Connect", cancel) ?: return null
        val next = Endpoint(service.host, service.port)
        if (!AdbAutomation.isLocal(next.host) || !probe(next, cancel) || cancel.cancelled) return null
        remember(next)
        return next
    }

    init {
        KadbCert.configure(OkioFilePrivateKeyStore(File(home, "adb-key.pem").absolutePath.toPath()))
        transports.select(if (persistent) endpoint?.toString() else null)
        updateMaintenance()
    }


    private fun persistentProbe(e: Endpoint, cancel: Cancellation, idleOnly: Boolean = false): Boolean? {
        if (cancel.cancelled || disposed || !persistent || endpoint != e) return null
        if (knownLocal(e) && !AdbAutomation.isLocal(e.host)) return false
        val lease = try {
            transports.acquire(e.toString(), cancel, idleOnly) { Kadb.create(e.host, e.port, 4000, 0) }
        } catch (_: Exception) {
            return false
        } ?: return null
        var ok = false
        try {
            val timeout = maintenance.schedule({ transports.invalidate(lease) }, 5000, TimeUnit.MILLISECONDS)
            try {
                ok = transports.valid(lease) && !cancel.cancelled && lease.client.shell("true").exitCode == 0 &&
                        transports.valid(lease) && !cancel.cancelled
                return ok
            } finally {
                timeout.cancel(false)
            }
        } catch (_: Exception) {
            return false
        } finally {
            transports.release(lease, ok && !cancel.cancelled)
        }
    }

    private fun maintainPersistent() {
        val stop = Cancellation()
        val snapshot = synchronized(this) {
            if (disposed || !persistent) return
            val e = endpoint ?: return
            maintenanceCancel = stop
            e to revision
        }
        val (e, expectedRevision) = snapshot
        try {
            val local = knownLocal(e)
            val health =
                if (!local || AdbAutomation.isLocal(e.host)) persistentProbe(e, stop, idleOnly = true) else false
            if (health != false || stop.cancelled || !local) return
            val service = AdbAutomation.find("Connect", stop, exclude = e.toString()) ?: return
            val next = Endpoint(service.host, service.port)
            if (!AdbAutomation.isLocal(next.host) || !probe(next, stop) || stop.cancelled) return
            synchronized(this) {
                if (!disposed && persistent && !stop.cancelled && endpoint == e && revision == expectedRevision) {
                    reverseClients.disconnect(e.toString()); knownEndpoints.remove(e); remember(next); saveRegistry()
                }
            }

        } finally {
            synchronized(this) { if (maintenanceCancel === stop) maintenanceCancel = null }
        }
    }

    private fun endpoint(s: String): Endpoint {
        val index =
            s.lastIndexOf(':'); require(index > 0) { "Use HOST:PORT (the wireless debugging screen shows both)." }
        val host = s.substring(0, index).removePrefix("[").removeSuffix("]")
        val port = s.substring(index + 1).toIntOrNull() ?: error("Invalid port")
        require(host.isNotBlank() && port in 1..65535) { "Invalid host or port" }
        return Endpoint(host, port)
    }

    internal fun openQuickFolderIfConnected(path: String, cancel: Cancellation): QuickCommands.AdbFolderResult {
        val commands = QuickCommands.adbFolderCommands(path)
        val selected = endpoint ?: return QuickCommands.AdbFolderResult.UNAVAILABLE
        if (cancel.cancelled || !AdbAutomation.isLocal(selected.host)) return QuickCommands.AdbFolderResult.UNAVAILABLE
        var verified = false
        return try {
            val client = Kadb.create(selected.host, selected.port, 1500, 2500)
            cancel.onCancel { client.close() }
            client.use { adb ->
                if (cancel.cancelled || endpoint != selected || adb.shell("true").exitCode != 0)
                    return QuickCommands.AdbFolderResult.UNAVAILABLE
                verified = true
                for (command in commands) {
                    if (cancel.cancelled || endpoint != selected) return QuickCommands.AdbFolderResult.UNAVAILABLE
                    val output = StringBuilder()
                    val exit = adb.openShell(command).use { stream ->
                        stream.closeStdin()
                        var code = 1
                        loop@ while (!cancel.cancelled) {
                            when (val packet = stream.read()) {
                                is AdbShellPacket.StdOut -> output.append(packet.payload.toString(Charsets.UTF_8))
                                is AdbShellPacket.StdError -> output.append(packet.payload.toString(Charsets.UTF_8))
                                is AdbShellPacket.Exit -> {
                                    code = packet.payload.first().toInt() and 255; break@loop
                                }
                            }
                        }
                        code
                    }
                    if (!cancel.cancelled && QuickCommands.adbFolderLaunchSucceeded(exit, output.toString()))
                        return QuickCommands.AdbFolderResult.OPENED
                }
                QuickCommands.AdbFolderResult.LAUNCH_FAILED
            }
        } catch (_: Exception) {
            if (verified) QuickCommands.AdbFolderResult.LAUNCH_FAILED else QuickCommands.AdbFolderResult.UNAVAILABLE
        } catch (_: LinkageError) {
            if (verified) QuickCommands.AdbFolderResult.LAUNCH_FAILED else QuickCommands.AdbFolderResult.UNAVAILABLE
        }
    }

    fun run(cwd: File, args: List<String>, out: ToolOutput, cancel: Cancellation): Int {
        var remaining = args
        var serial: String? = null
        var usbOnly = false
        var wirelessOnly = false
        when (remaining.firstOrNull()) {
            "-s" -> {
                require(remaining.size >= 3) { "Usage: adb -s SERIAL COMMAND" }; serial = remaining[1]; remaining =
                    remaining.drop(2)
            }

            "-d" -> {
                usbOnly = true; remaining = remaining.drop(1)
            }

            "-e" -> {
                wirelessOnly = true; remaining = remaining.drop(1)
            }
        }
        val cmd = remaining.firstOrNull() ?: "help"
        val a = remaining.drop(1)
        val explicit = serial != null || usbOnly || wirelessOnly
        if (explicit) require(
            cmd in setOf(
                "shell",
                "logcat",
                "install",
                "install-multiple",
                "uninstall",
                "push",
                "pull",
                "bugreport",
                "reverse",
                "usb"
            )
        ) { "Device selectors apply to device commands. See adb help." }
        check(!disposed) { "ADB client is closed." }
        when (cmd) {
            "connection-mode" -> {
                require(
                    a.size <= 1 && (a.isEmpty() || a[0] in setOf(
                        "on-demand",
                        "persistent"
                    ))
                ) { "Usage: adb connection-mode [on-demand|persistent]" }
                if (a.isNotEmpty() && !cancel.cancelled) {
                    setMode(a[0] == "persistent")
                    if (persistent) endpoint?.let {
                        if (!knownLocal(it) || AdbAutomation.isLocal(it.host)) persistentProbe(
                            it,
                            cancel
                        )
                    }
                }
                out.print(if (persistent) "persistent\n" else "on-demand\n")
                return if (cancel.cancelled) 130 else 0
            }

            "help", "--help" -> {
                out.print(
                    """Embedded ADB (Kadb 2.1.5, BoringSSL wireless pairing)
Enable Developer options > Wireless debugging for Wi-Fi, or USB debugging on a USB target.
  adb pair HOST:PAIR_PORT SIX_DIGIT_CODE
  adb connect HOST:CONNECT_PORT
  adb devices [-l]
  adb select HOST:CONNECT_PORT
  adb reconnect
  adb disconnect [HOST:CONNECT_PORT]
  adb connection-mode [on-demand|persistent]
  adb -s SERIAL COMMAND
  adb -d COMMAND (one USB device)
  adb -e COMMAND (one registered wireless device)
  adb -d usb (authorize and test USB)
  adb shell <command>
  adb logcat [OPTIONS]
  adb install [-r] FILE.apk
  adb install-multiple [-r] BASE.apk SPLIT.apk ...
  adb uninstall PACKAGE
  adb push LOCAL REMOTE (files or directories)
  adb pull REMOTE LOCAL (files or directories)
  adb bugreport [FILE.zip|DIRECTORY]
  adb reverse [--no-rebind] tcp:DEVICE_PORT tcp:HOST_PORT
  adb reverse --list | --remove tcp:DEVICE_PORT | --remove-all
Wireless: connect registers and selects an endpoint. The selected wireless device remains the default; use -s for other targets. USB uses Android's permission dialog and an exclusive connection; USB IDs change after unplugging. Reverse retains a connection while mappings exist, targets host loopback TCP only, and ends on disconnect or plugin shutdown. No desktop ADB server or interactive remote shell.
Use ADB setup for discovery and private pairing. Local wireless devices reconnect automatically when their port changes. Keep the pairing dialog open and enter its code in split screen or the pairing notification.
"""
                ); return 0
            }

            "version", "--version" -> {
                out.print("Embedded ADB client: Kadb 2.1.5 (BoringSSL pairing, Xerauq reverse TCP)\n"); return 0
            }

            "pair", "pair-local" -> {
                val local = cmd == "pair-local"
                require(a.size == if (local) 1 else 2) { "Usage: adb pair HOST:PAIR_PORT SIX_DIGIT_CODE" }
                val code = a.last()
                require(code.matches(Regex("[0-9]{6}"))) { "Enter a six-digit pairing code." }
                val expectedRevision = selectionRevision()
                val e = if (local) {
                    val service = AdbAutomation.find("Pair", cancel)
                        ?: error("No unique pairing service on this phone. Keep the pairing-code dialog open and try again.")
                    require(AdbAutomation.isLocal(service.host)) { "Pairing service is not on this phone." }
                    Endpoint(service.host, service.port)
                } else endpoint(a[0])
                if (cancel.cancelled) return 130
                val library = TerminalHost.registration?.nativeLibrary("xerauq_adbcrypto")?.toFile()
                    ?: error("BoringSSL pairing library is missing from the installed plugin.")
                Spake2Context.load(library.absolutePath)
                runBlocking {
                    val job = coroutineContext[Job]
                    cancel.onCancel { job?.cancel() }
                    try {
                        Kadb.pair(e.host, e.port, code, "CodeAssist Terminal")
                    } catch (ex: Exception) {
                        error((ex.message ?: ex.javaClass.simpleName).replace(code, "[redacted]"))
                    }
                }
                if (cancel.cancelled) return 130
                out.print("Paired with $e.\n")
                val connected = afterPair(e, expectedRevision, cancel)
                if (cancel.cancelled) return 130
                if (connected != null) {
                    val live = !persistent || persistentProbe(connected, cancel) == true
                    if (cancel.cancelled) return 130
                    if (live) out.print("Connected to $connected automatically.\n")
                    else out.print("Paired; saved $connected. Persistent connection not yet verified.\n")
                } else out.print("Pairing succeeded. If automatic connection is unavailable, select the connection port in ADB setup.\n")
                return 0
            }

            "connect", "reconnect" -> {
                val expectedRevision = selectionRevision()
                val e = if (cmd == "reconnect") {
                    require(a.isEmpty()); endpoint ?: connectPendingLocal(cancel)
                    ?: error("No saved endpoint. Open ADB setup.")
                } else {
                    require(a.size == 1) { "Usage: adb connect HOST:CONNECT_PORT" }; endpoint(a[0])
                }
                if (cmd == "reconnect" && knownLocal(e)) {
                    val next = recoverLocal(e, cancel)
                    if (cancel.cancelled) return 130
                    checkNotNull(next) { "Wireless debugging unavailable. Enable it or select the current connection address in ADB setup." }
                    val live = !persistent || persistentProbe(next, cancel) == true
                    if (cancel.cancelled) return 130
                    check(live) { "Persistent connection not yet verified. Retry Connect or Reconnect." }
                    out.print("Connected to $next\n"); return 0
                }
                val client = Kadb.create(e.host, e.port, 10000, 10000)
                cancel.onCancel { client.close() }
                client.use {
                    val response = it.shell("echo connected"); check(response.exitCode == 0) { response.errorOutput }
                }
                val saved = synchronized(this) {
                    if (cancel.cancelled || disposed || (revision != expectedRevision && endpoint != e)) false
                    else {
                        remember(e); true
                    }
                }
                if (saved) {
                    val live = !persistent || persistentProbe(e, cancel) == true
                    if (!cancel.cancelled) {
                        check(live) { "Persistent connection not yet verified. Retry Connect or Reconnect." }
                        out.print("Connected to $e\n")
                    }
                }
                return if (!saved || cancel.cancelled) 130 else 0
            }

            "select" -> {
                require(a.size == 1) { "Usage: adb select HOST:CONNECT_PORT" }
                val e = endpoint(a[0])
                synchronized(this) {
                    require(e in knownEndpoints) { "Unknown wireless endpoint; run adb connect first" }; remember(
                    e
                )
                }
                out.print("Selected $e\n"); return 0
            }

            "disconnect", "kill-server" -> {
                require(a.size <= 1 && (cmd != "kill-server" || a.isEmpty())) { "Usage: adb disconnect [HOST:CONNECT_PORT]" }
                forget(a.firstOrNull()?.let { endpoint(it) }); out.print("Disconnected\n"); return 0
            }

            "devices" -> {
                require(a.isEmpty() || a == listOf("-l")) { "Usage: adb devices [-l]" }
                out.print("List of devices attached\n")
                val e = endpoint ?: connectPendingLocal(cancel)
                val next = if (e == null) null else if (persistent) {
                    val local = knownLocal(e)
                    if ((!local || AdbAutomation.isLocal(e.host)) && persistentProbe(e, cancel) == true) e
                    else if (local && !cancel.cancelled) recoverLocal(e, cancel)?.takeIf {
                        persistentProbe(
                            it,
                            cancel
                        ) == true
                    }
                    else null
                } else if (knownLocal(e)) recoverLocal(e, cancel) else e.takeIf { probe(it, cancel, 5000) }
                if (cancel.cancelled) return 130
                val current = next ?: e
                if (current != null) out.print("$current\t${if (next != null) "device" else "offline"}${if (a.isNotEmpty()) " transport:wireless selected:true" else ""}\n")
                for (other in registeredEndpoints().filter { it != current && it != e }) {
                    if (cancel.cancelled) return 130
                    val online = probe(other, cancel, 4000)
                    if (cancel.cancelled) return 130
                    out.print("$other\t${if (online) "device" else "offline"}${if (a.isNotEmpty()) " transport:wireless" else ""}\n")
                }
                for (device in usb.devices()) {
                    if (cancel.cancelled) return 130
                    val state = usb.state(device)
                    val status = if (state == "available") {
                        val stop = Cancellation()
                        cancel.onCancel { stop.cancel() }
                        val timeout = maintenance.schedule({ stop.cancel() }, 5000, TimeUnit.MILLISECONDS)
                        try {
                            val live = runCatching {
                                usb.use(
                                    device,
                                    out,
                                    stop,
                                    requestPermission = false
                                ) { it.shell("true").exitCode == 0 }
                            }.getOrDefault(false)
                            if (live && !stop.cancelled) "device" else "offline"
                        } finally {
                            timeout.cancel(false)
                        }
                    } else state
                    if (cancel.cancelled) return 130
                    out.print(
                        "${usb.id(device)}\t$status${
                            if (a.isNotEmpty()) " transport:usb vendor:${
                                device.vendorId.toString(
                                    16
                                )
                            } product:${device.productId.toString(16)}" else ""
                        }\n"
                    )
                }
                return 0
            }
        }
        if (usbOnly || serial?.startsWith("usb:") == true || cmd == "usb") {
            require(!wirelessOnly && (serial == null || serial.startsWith("usb:"))) { "Use adb -d usb or adb -s USB_ID usb" }
            val candidates = usb.devices().filter { serial == null || usb.id(it) == serial }
            require(candidates.size == 1) { if (candidates.isEmpty()) "No matching USB ADB device. Use USB host/OTG and enable USB debugging on the target." else "Multiple USB devices; use adb -s SERIAL COMMAND (see adb devices -l)." }
            return usb.use(candidates.single(), out, cancel) { client ->
                if (cmd == "usb") {
                    require(a.isEmpty()) { "Usage: adb -d usb" }
                    check(client.shell("true").exitCode == 0) { "USB ADB authorization failed" }
                    if (cancel.cancelled) 130 else {
                        out.print("Connected to ${usb.id(candidates.single())} via USB\n"); 0
                    }
                } else executeCommand(client, cwd, cmd, a, out, cancel)
            }
        }
        if (serial != null || wirelessOnly) {
            val target = if (serial != null) endpoint(serial) else registeredEndpoints().singleOrNull()
                ?: error("Expected exactly one registered wireless device. Use adb -s SERIAL COMMAND.")
            require(target in registeredEndpoints()) { "Unknown wireless endpoint; run adb connect first" }

            if (cmd == "reverse") return reverseClients.use(
                target.toString(),
                cancel,
                { Kadb.create(target.host, target.port, 10000, 0) }) { ReverseAdbCommand.run(it, a, out, cancel) }
            val client = Kadb.create(target.host, target.port, 10000, 0)
            cancel.onCancel { client.close() }
            client.use { return executeCommand(it, cwd, cmd, a, out, cancel, AdbAutomation.isLocal(target.host)) }
        }
        val selected = endpoint ?: connectPendingLocal(cancel)
        ?: run { if (cancel.cancelled) return 130; error("No wireless device selected. Run adb pair/connect or use adb -d COMMAND for USB.") }
        val canReuse =
            persistent && (!knownLocal(selected) || AdbAutomation.isLocal(selected.host)) && transports.hasHealthyIdle(
                selected.toString()
            )
        val e = if (canReuse) selected else if (knownLocal(selected)) recoverLocal(selected, cancel)
            ?: run { if (cancel.cancelled) return 130; error("Wireless debugging unavailable. Enable it or reconnect in ADB setup.") }
        else selected
        if (cancel.cancelled) return 130
        if (cmd == "reverse") return reverseClients.use(
            e.toString(),
            cancel,
            { Kadb.create(e.host, e.port, 10000, 0) }) { ReverseAdbCommand.run(it, a, out, cancel) }

        if (persistent) {
            val lease = transports.acquire(e.toString(), cancel) { Kadb.create(e.host, e.port, 10000, 0) }
                ?: run { if (cancel.cancelled) return 130; error("ADB selection changed. Retry the command.") }
            var completed = false
            try {
                if (!transports.valid(lease) || cancel.cancelled) return 130
                val result = executeCommand(lease.client, cwd, cmd, a, out, cancel, AdbAutomation.isLocal(e.host))
                completed = !cancel.cancelled && transports.valid(lease)
                return if (!completed) 130 else result
            } finally {
                transports.release(lease, completed && !cancel.cancelled)
            }
        }
        val client = Kadb.create(e.host, e.port, 10000, 0)
        cancel.onCancel { client.close() }
        client.use { adb -> return executeCommand(adb, cwd, cmd, a, out, cancel, AdbAutomation.isLocal(e.host)) }
    }

    private fun executeCommand(
        adb: Kadb,
        cwd: File,
        cmd: String,
        a: List<String>,
        out: ToolOutput,
        cancel: Cancellation,
        sameDevice: Boolean = false
    ): Int {
        return when (cmd) {
            "shell", "logcat" -> {
                require(cmd == "logcat" || a.isNotEmpty()) { "Use adb shell <command>; interactive remote shell is not supported yet." }

                val command = if (cmd == "logcat") (listOf("logcat") + a).joinToString(
                    " ",
                    transform = ::shellQuote
                ) else if (a.size == 1) a[0] else a.joinToString(" ", transform = ::shellQuote)
                adb.openShell(command).use { stream ->
                    stream.closeStdin()
                    var code = 1
                    loop@ while (!cancel.cancelled) {
                        when (val packet = stream.read()) {
                            is AdbShellPacket.StdOut -> out.bytes(packet.payload)
                            is AdbShellPacket.StdError -> out.bytes(packet.payload, true)
                            is AdbShellPacket.Exit -> {
                                code = packet.payload.first().toInt() and 255; break@loop
                            }
                        }
                    }; code
                }
            }

            "install" -> {
                require(a.isNotEmpty()) { "Usage: adb install [-r] FILE.apk" };
                val f = resolve(cwd, a.last()); require(f.isFile) { "APK not found: $f" }; adb.install(
                    f,
                    *a.dropLast(1).toTypedArray()
                ); out.print("Success\n"); 0
            }

            "uninstall" -> {
                require(a.size == 1); adb.uninstall(a[0]); out.print("Success\n"); 0
            }

            "push" -> {
                require(a.size == 2) { "Usage: adb push LOCAL REMOTE" }; AdvancedAdbFiles.push(
                    adb,
                    resolve(cwd, a[0]),
                    a[1],
                    out,
                    cancel,
                    sameDevice
                ); 0
            }

            "pull" -> {
                require(a.size == 2) { "Usage: adb pull REMOTE LOCAL" }; AdvancedAdbFiles.pull(
                    adb,
                    a[0],
                    resolve(cwd, a[1]),
                    out,
                    cancel,
                    sameDevice
                ); 0
            }

            "install-multiple" -> {
                val firstFile = a.indexOfFirst { it.endsWith(".apk", ignoreCase = true) }
                require(
                    firstFile >= 0 && a.size - firstFile >= 2 && a.drop(firstFile).all {
                        it.endsWith(
                            ".apk",
                            ignoreCase = true
                        )
                    }) { "Usage: adb install-multiple [OPTIONS] BASE.apk SPLIT.apk ..." }
                val files = a.drop(firstFile).map { resolve(cwd, it) }
                require(files.all { it.isFile }) { "APK not found: ${files.firstOrNull { !it.isFile }}" }
                require(files.map { it.canonicalFile }.distinct().size == files.size && files.map { it.name }
                    .distinct().size == files.size) { "Duplicate APK file or split filename" }
                if (cancel.cancelled) return 130
                adb.installMultiple(files, *a.take(firstFile).toTypedArray())
                if (cancel.cancelled) return 130
                out.print("Success\n"); 0
            }

            "bugreport" -> {
                AdvancedAdbFiles.bugreport(adb, cwd, a, out, cancel); 0
            }

            "reverse" -> ReverseAdbCommand.run(adb, a, out, cancel)
            else -> {
                out.error("Unsupported ADB command: $cmd. See adb help.\n"); 2
            }
        }
    }

    private fun resolve(cwd: File, path: String): File = File(path).let { if (it.isAbsolute) it else File(cwd, path) }
}
