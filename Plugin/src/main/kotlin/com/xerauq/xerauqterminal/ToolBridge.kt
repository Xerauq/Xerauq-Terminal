package com.xerauq.xerauqterminal

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class ToolBridge(private val home: File) : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port = server.localPort
    val token =
    ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val workers = Executors.newFixedThreadPool(8) { r -> Thread(r, "terminal-tool").apply { isDaemon = true } }
    private val adbDelegate = lazy {
        check(!closed.get()) { "Terminal bridge is closed." }
        AdbCommands(home).also {
            if (closed.get()) {
                it.close(); error("Terminal bridge is closed.")
            }
        }
    }
    private val adb by adbDelegate
    private val closed = AtomicBoolean(false)
    private val direct = ConcurrentHashMap.newKeySet<Cancellation>()

    init {
        Thread({
                while (!closed.get()) {
                    try {
                        val client = server.accept()
                        if (clients.size >= 16 || closed.get()) {
                            client.close(); continue
                        }
                        clients.add(client)
                        try {
                            workers.execute { serve(client) }
                        } catch (_: Exception) {
                            clients.remove(client); client.close()
                        }
                    } catch (_: Exception) {
                        if (closed.get()) break
                    }
                }
            }, "terminal-tool-listener").apply { isDaemon = true; start() }
    }

    fun runAdb(args: List<String>, output: ToolOutput, cancel: Cancellation): Int {
        check(!closed.get()) { "Terminal bridge is closed." }
        direct.add(cancel)
        try {
            check(!closed.get()) { "Terminal bridge is closed." }
            return adb.run(home, args, output, cancel)
        } finally {
            direct.remove(cancel)
        }
    }

    internal fun openQuickFolderIfConnected(path: String, cancel: Cancellation): QuickCommands.AdbFolderResult {
        if (closed.get() || cancel.cancelled) return QuickCommands.AdbFolderResult.UNAVAILABLE
        direct.add(cancel)
        try {
            if (closed.get() || cancel.cancelled) return QuickCommands.AdbFolderResult.UNAVAILABLE
            return adb.openQuickFolderIfConnected(path, cancel)
        } finally {
            direct.remove(cancel)
        }
    }

    private fun serve(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 5000
                val input = DataInputStream(s.getInputStream().buffered())
                val out = ToolOutput(DataOutputStream(s.getOutputStream().buffered()))
                fun field(max: Int): String {
                    val n = input.readInt(); require(n in 0..max); return ByteArray(n).also { input.readFully(it) }
                    .toString(Charsets.UTF_8)
                }

                val supplied = field(128)
                if (!MessageDigest.isEqual(token.toByteArray(), supplied.toByteArray())) return
                val cwd = File(field(8192)); require(cwd.isDirectory)
                val count = input.readInt(); require(count in 1..256)
                var total = 0
                val args = List(count) { field(65536).also { total += it.length; require(total <= 262144) } }
                s.soTimeout = 0
                val cancel = Cancellation()
                val monitor = Thread({
                        try {
                            while (input.read() >= 0) { /* No stdin protocol in v1. */
                            }
                        } catch (_: Exception) {
                        }
                        cancel.cancel()
                    }, "terminal-tool-cancel").apply { isDaemon = true; start() }
                try {
                    val code = try {
                        when (args.first()) {
                            "git" -> GitCommands.run(cwd, args.drop(1), out, cancel)
                            "adb" -> adb.run(cwd, args.drop(1), out, cancel)
                            "doctor" -> DependencyDoctor.run(cwd, args.drop(1), out, cancel)
                            "xq" -> TerminalUtilities.run(cwd, args.drop(1), out, cancel)
                            "editor-open" -> {
                                if (args.size == 3 && args[2] == "--help") {
                                    out.print("Usage: open FILE\nOpen a file in the current CodeAssist project.\n")
                                    0
                                } else {
                                    require(args.size == 3) {
                                        "Usage: open FILE"
                                    }

                                    val sessionId = args[1].toIntOrNull()
                                    ?: error("Invalid terminal session.")

                                    val session = TerminalHost.editorSession(sessionId)
                                    ?: error("The CodeAssist terminal session is unavailable.")

                                    session.requestEditorOpen(cwd, args[2], cancel)
                                    out.print("Editor request sent.\n")
                                    0
                                }
                            }
                            else -> {
                                out.error("Unknown tool\n"); 127
                            }
                        }
                    } catch (e: Throwable) {
                        if (!cancel.cancelled) out.error("${args.first()}: ${e.message ?: e.javaClass.simpleName}\n")
                        1
                    }
                    if (!cancel.cancelled) out.exit(code)
                } finally {
                    s.close(); monitor.interrupt()
                }
            }
        } catch (_: Exception) { /* A closed pipe or malformed client is isolated from the IDE. */
        } finally {
            clients.remove(socket)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        clients.forEach { runCatching { it.close() } }; clients.clear(); direct.forEach { it.cancel() }; workers.shutdownNow()
        synchronized(adbDelegate) { if (adbDelegate.isInitialized()) runCatching { adb.close() } }
    }
}

internal class Cancellation {
    @Volatile
    var cancelled = false; private set
    private var action: (() -> Unit)? = null
    fun onCancel(block: () -> Unit) {
        val now = synchronized(this) {
            if (cancelled) true else {
                action = block; false
            }
        }
        if (now) runCatching { block() }
    }

    fun cancel() {
        val block = synchronized(this) {
            if (cancelled) return; cancelled = true; action.also {
                action = null
            }
        }; runCatching { block?.invoke() }
    }
}

internal class ToolOutput private constructor(
    private val output: DataOutputStream?,
    private val sink: ((String) -> Unit)?
) {
    constructor(output: DataOutputStream) : this(output, null)
    constructor(sink: (String) -> Unit) : this(null, sink)

    @Synchronized
    fun bytes(bytes: ByteArray, error: Boolean = false) {
        val output = output ?: run { sink?.invoke(bytes.toString(Charsets.UTF_8)); return }
        var i = 0
        while (i < bytes.size) {
            val n =
            minOf(16384, bytes.size - i); output.writeByte(if (error) 1 else 0); output.writeInt(n); output.write(
                bytes,
                i,
                n
            ); output.flush(); i += n
        }
    }

    fun print(s: String) = bytes(s.toByteArray(Charsets.UTF_8))
    fun error(s: String) = bytes(s.toByteArray(Charsets.UTF_8), true)
    @Synchronized
    fun exit(code: Int) {
        output?.apply { writeByte(2); writeInt(4); writeInt(code); flush() }
    }
}
