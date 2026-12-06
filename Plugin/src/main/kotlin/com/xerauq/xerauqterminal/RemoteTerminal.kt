package com.xerauq.xerauqterminal

import com.jcraft.jsch.*
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64

internal data class RemoteSeed(val sftp: Boolean, val user: String = "", val host: String = "", val port: String = "22",
    val fingerprint: String = "", val algorithm: String = "Auto", val keyPath: String = "")

internal fun remoteShortcut(line: String): RemoteSeed? {
    val match = Regex("""^\s*(ssh|sftp)(?:\s+-(p|P)\s+([0-9]{1,5}))?(?:\s+([A-Za-z0-9_.-]+)@([A-Za-z0-9.:%_-]+))?\s*$""").matchEntire(line) ?: return null
    val (mode, option, port, user, host) = match.destructured
    if (option.isNotEmpty() && option != (if (mode == "ssh") "p" else "P")) return null
    return RemoteSeed(mode == "sftp", user, host, port.ifEmpty { "22" })
}

internal class RemoteRequest(val sftp: Boolean, val host: String, val port: Int, val user: String,
    val fingerprint: String, val hostAlgorithm: String, val keyPath: String, val secret: ByteArray) {
    fun wipe() = secret.fill(0)
}

internal object RemoteSyntax {
    val algorithms = listOf("Auto", "ssh-ed25519", "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521", "RSA (SHA-2)")
    fun fingerprint(key: ByteArray): String = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key))
    fun validFingerprint(value: String): Boolean = runCatching {
        value.startsWith("SHA256:") && value.length == 50 &&
        Base64.getDecoder().decode(value.substring(7)).let { it.size == 32 && Base64.getEncoder().withoutPadding().encodeToString(it) == value.substring(7) }
    }.getOrDefault(false)
    fun safe(value: String): String = value.map { if (it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069') '�' else it }.joinToString("")
    fun words(line: String): List<String> {
        require(line.length <= 16384 && line.none { it.isISOControl() && it != '\t' }) { "Invalid command text." }
        val result = mutableListOf<String>(); val word = StringBuilder()
        var quote = '\u0000'; var escaped = false; var started = false
        for (c in line) {
            if (escaped) { word.append(c); escaped = false; started = true; continue }
            if (quote != '\'' && c == '\\') { escaped = true; started = true; continue }
            if (quote != '\u0000') { if (c == quote) quote = '\u0000' else word.append(c); continue }
            when { c == '\'' || c == '"' -> { quote = c; started = true }
                c.isWhitespace() -> if (started) { result.add(word.toString()); word.setLength(0); started = false }
                else -> { word.append(c); started = true } }
        }
        require(!escaped && quote == '\u0000') { "Unclosed quote or escape." }
        if (started) result.add(word.toString())
        return result
    }
    fun remotePath(path: String): String {
        require(path.isNotEmpty() && path.none { it in "*?[]\\" || it.isISOControl() }) { "Use a single literal remote path (no wildcards or backslashes)." }
        return path
    }
    fun localPath(cwd: File, path: String): File {
        require(path.isNotEmpty() && path.none { it.isISOControl() }) { "Invalid local path." }
        return (if (File(path).isAbsolute) File(path) else File(cwd, path)).absoluteFile
    }
}

internal class PinnedHost(private val expected: String) : HostKeyRepository {
    @Volatile var observed: String? = null; private set
    override fun check(host: String, key: ByteArray): Int {
        val actual = RemoteSyntax.fingerprint(key); observed = actual
        return if (MessageDigest.isEqual(expected.toByteArray(Charsets.US_ASCII), actual.toByteArray(Charsets.US_ASCII))) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }
    override fun add(hostkey: HostKey, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID() = "Xerauq session fingerprint"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

internal class RemoteTerminal(private val request: RemoteRequest, private val project: String) {
    @Volatile private var session: Session? = null
    @Volatile private var socket: Socket? = null
    @Volatile private var channel: Channel? = null
    @Volatile private var writer: OutputStream? = null
    @Volatile private var stopping = false
    @Volatile private var sftpCommands: SftpCommands? = null
    private val forwards = mutableListOf<RemoteForward>()
    val sftp get() = request.sftp
    @Synchronized fun forwardingList(): List<RemoteForward> = forwards.toList()
    @Synchronized fun addForward(spec: RemoteForward): RemoteForward {
        require(!sftp && !stopping) { "An active SSH shell is required." }
        spec.validate()
        val s = session?.takeIf { it.isConnected } ?: error("SSH is not connected.")
        require(forwards.none { it.remote == spec.remote && it.listen == spec.listen }) { "Port is already forwarded." }
        val actual = if (spec.remote) {
            s.setPortForwardingR("127.0.0.1", spec.listen, spec.target, spec.port); spec
        } else spec.copy(listen = s.setPortForwardingL("127.0.0.1", spec.listen, spec.target, spec.port))
        check(!stopping && s.isConnected) { "SSH disconnected." }
        forwards.add(actual)
        return actual
    }
    @Synchronized fun removeForward(spec: RemoteForward) {
        val s = session?.takeIf { it.isConnected && !stopping } ?: error("SSH is not connected.")
        require(spec in forwards) { "Forward not found." }
        if (spec.remote) s.delPortForwardingR("127.0.0.1", spec.listen)
        else s.delPortForwardingL("127.0.0.1", spec.listen)
        forwards.remove(spec)
    }
    private fun ensureOpen() = check(!stopping) { "Connection closed." }
    fun run(size: PtyViewport, ready: () -> Unit, output: (String) -> Unit) {
        val jsch = JSch()
        val pin = PinnedHost(request.fingerprint)
        try {
            ensureOpen()
            require(RemoteSyntax.validFingerprint(request.fingerprint)) { "A verified SHA256 host fingerprint is required." }
            if (request.keyPath.isNotBlank()) {
                val key = RemoteSyntax.localPath(File(project), request.keyPath)
                require(key.isFile && key.canRead() && key.length() in 1..1048576) { "Private key is unreadable or too large." }
                val bytes = key.readBytes()
                try { jsch.addIdentity("Xerauq session key", bytes, null, request.secret.takeIf { it.isNotEmpty() }) } finally { bytes.fill(0) }
            }
            val s = jsch.getSession(request.user, request.host, request.port)
            session = s
            s.hostKeyRepository = pin
            s.setConfig("StrictHostKeyChecking", "yes")
            s.setConfig("host_certificate_to_key_fallback", "no")
            s.setConfig("PreferredAuthentications", if (request.keyPath.isBlank()) "password" else "publickey")
            s.setConfig("server_host_key", when (request.hostAlgorithm) {
                    "Auto" -> "ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256"
                    "RSA (SHA-2)" -> "rsa-sha2-512,rsa-sha2-256"
                    else -> request.hostAlgorithm
            })
            s.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
            s.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
            s.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
            s.setConfig("compression.c2s", "none"); s.setConfig("compression.s2c", "none")
            s.serverAliveInterval = 15000; s.serverAliveCountMax = 3
            s.setSocketFactory(object : SocketFactory {
                    override fun createSocket(host: String, port: Int): Socket {
                        val candidate = Socket(); socket = candidate
                        try { ensureOpen(); candidate.connect(InetSocketAddress(host, port), 15000); ensureOpen(); return candidate }
                        catch (e: Exception) { runCatching { candidate.close() }; throw e }
                    }
                    override fun getInputStream(socket: Socket) = socket.getInputStream()
                    override fun getOutputStream(socket: Socket) = socket.getOutputStream()
            })
            if (request.keyPath.isBlank()) s.setPassword(request.secret)
            output("Connecting to ${RemoteSyntax.safe(request.user)}@${RemoteSyntax.safe(request.host)}:${request.port}…\r\n")
            ensureOpen(); s.connect(15000); request.wipe(); jsch.removeAllIdentity(); ensureOpen()
            if (request.sftp) {
                val c = s.openChannel("sftp") as ChannelSftp; channel = c
                c.connect(15000); ensureOpen()
                val commands = SftpCommands(c, File(project), output); sftpCommands = commands
                commands.greeting(); ready()
                while (!stopping && s.isConnected && c.isConnected) Thread.sleep(150)
            } else {
                val c = s.openChannel("shell") as ChannelShell; channel = c
                c.setPty(true); c.setPtyType("xterm-256color", size.columns, size.rows, 0, 0)
                val input = c.inputStream; writer = c.outputStream
                val extended = c.extInputStream
                c.connect(15000); ensureOpen(); ready()
                val err = Thread({ runCatching { read(extended, output) } }, "xerauq-ssh-stderr").apply { isDaemon = true; start() }
                read(input, output)
                runCatching { err.join(300) }
                if (!stopping) output("\r\n[SSH session ended: ${c.exitStatus}]\r\n")
            }
        } catch (e: Exception) {
            if (!stopping) {
                val actual = pin.observed
                if (actual != null && actual != request.fingerprint) output("\r\nHost key verification failed. Server presented $actual. Verify independently before reconnecting.\r\n")
                else output("\r\n${if (request.sftp) "SFTP" else "SSH"} error: ${RemoteSyntax.safe(e.message ?: e.javaClass.simpleName)}\r\n")
            }
        } finally { request.wipe(); runCatching { jsch.removeAllIdentity() }; close() }
    }
    private fun read(input: java.io.InputStream, output: (String) -> Unit) {
        InputStreamReader(input, Charsets.UTF_8).use { reader ->
            val chars = CharArray(4096)
            while (!stopping) { val n = reader.read(chars); if (n < 0) break; if (n > 0) output(String(chars, 0, n)) }
        }
    }
    fun send(bytes: ByteArray) {
        if (stopping) return
        if (sftp) sftpCommands?.command(bytes.toString(Charsets.UTF_8).removeSuffix("\n").removeSuffix("\r"))
        else writer?.let { it.write(bytes); it.flush() }
    }
    fun resize(size: PtyViewport) { (channel as? ChannelShell)?.setPtySize(size.columns, size.rows, 0, 0) }
    fun close() {
        stopping = true
        runCatching { socket?.close() }; runCatching { channel?.disconnect() }; runCatching { session?.disconnect() }
    }
}

private class SftpCommands(private val channel: ChannelSftp, private var local: File, private val output: (String) -> Unit) {
    private fun print(text: String) = output(RemoteSyntax.safe(text) + "\r\n")
    fun greeting() { print("SFTP connected. Type help for commands. Local directory: ${local.absolutePath}"); output("sftp> ") }
    fun command(line: String) {
        if (line == "\u0004") { channel.disconnect(); return }
        try {
            val words = RemoteSyntax.words(line)
            if (words.isEmpty()) return
            print(line)
            val args = words.drop(1)
            fun count(min: Int, max: Int = min) = require(args.size in min..max) { "Invalid arguments. Type help." }
            fun rp(i: Int) = RemoteSyntax.remotePath(args[i])
            fun lp(i: Int) = RemoteSyntax.localPath(local, args[i])
            when (words[0]) {
                "help", "?" -> { count(0); print("pwd | lpwd | cd REMOTE | lcd LOCAL | ls [REMOTE] | lls [LOCAL]"); print("get REMOTE [NEW_LOCAL_FILE] | put LOCAL [REMOTE_FILE]"); print("mkdir REMOTE | rename OLD NEW | rm FILE | rmdir DIR | quit"); print("get never overwrites local files. put and rename may overwrite remote files; use explicit paths. No wildcard or recursive transfers.") }
                "pwd" -> { count(0); print(channel.pwd()) }
                "lpwd" -> { count(0); print(local.absolutePath) }
                "cd" -> { count(1); channel.cd(rp(0)) }
                "lcd" -> { count(1); val dir = lp(0); require(dir.isDirectory) { "Local directory not found." }; local = dir.canonicalFile }
                "ls" -> { count(0, 1); var n = 0; channel.ls(if (args.isEmpty()) "." else rp(0)) { entry ->
                        if (n++ >= 5000) { print("[Listing limited to 5000 entries]"); ChannelSftp.LsEntrySelector.BREAK }
                        else { print(entry.longname); ChannelSftp.LsEntrySelector.CONTINUE }
                } }
                "lls" -> { count(0, 1); val dir = if (args.isEmpty()) local else lp(0); val entries = dir.listFiles() ?: error("Cannot list local directory."); entries.take(5000).forEach { print(it.name + if (it.isDirectory) "/" else "") }; if (entries.size > 5000) print("[Listing limited to 5000 entries]") }
                "get" -> {
                    count(1, 2); val remote = rp(0); require(!channel.stat(remote).isDir) { "Only individual files are supported." }
                    val destination = if (args.size == 2) lp(1) else RemoteSyntax.localPath(local, remote.substringAfterLast('/').also { require(it.isNotEmpty() && it != "." && it != "..") })
                    require(destination.parentFile?.isDirectory == true) { "Local destination directory does not exist." }
                    val stream = Files.newOutputStream(destination.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                    var complete = false
                    try { stream.use { channel.get(remote, it) }; complete = true }
                    finally { if (!complete) print("Transfer incomplete; partial file retained at ${destination.absolutePath}") }
                    print("Downloaded ${destination.absolutePath}")
                }
                "put" -> { count(1, 2); val source = lp(0); require(source.isFile && source.canRead()) { "Local file is unreadable." }; val target = if (args.size == 2) rp(1) else RemoteSyntax.remotePath(source.name); source.inputStream().use { channel.put(it, target, ChannelSftp.OVERWRITE) }; print("Uploaded $target") }
                "mkdir" -> { count(1); channel.mkdir(rp(0)) }
                "rename" -> { count(2); channel.rename(rp(0), rp(1)) }
                "rm" -> { count(1); channel.rm(rp(0)) }
                "rmdir" -> { count(1); channel.rmdir(rp(0)) }
                "exit", "quit", "bye" -> { count(0); channel.disconnect() }
                else -> print("Unknown SFTP command. Type help.")
            }
        } catch (e: Exception) { print("SFTP: ${e.message ?: e.javaClass.simpleName}") }
        finally { if (channel.isConnected) output("sftp> ") }
    }
}
