package com.xerauq.xerauqterminal

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal fun exportFile(project: String, prefix: String, write: (File) -> Unit): File {
    val root = File(project).canonicalFile
    require(root.isDirectory) { "Project directory unavailable" }
    val dir = File(root, "terminal-logs").canonicalFile
    require(dir.parentFile == root) { "Export directory must be inside the project" }
    check(dir.isDirectory || dir.mkdirs()) { "Cannot create export directory" }
    val file = File(dir, "$prefix-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.txt")
    check(file.createNewFile()) { "Export file already exists" }
    try {
        write(file); return file
    } catch (e: Throwable) {
        file.delete(); throw e
    }
}

internal fun localLogArgs(buffer: String, level: String, pid: String, live: Boolean): List<String> {
    require(buffer in listOf("crash", "main", "system", "all"))
    require(level in listOf("V", "D", "I", "W", "E", "F"))
    require(pid.isEmpty() || (pid.toIntOrNull() ?: 0) > 0) { "PID must be a positive number" }
    return buildList {
        addAll(listOf("/system/bin/logcat", "-b", buffer, "-v", "threadtime"))
        if (live) addAll(listOf("-T", "1")) else add("-d")
        if (pid.isNotEmpty()) add("--pid=$pid")
        add("*:$level")
    }
}

internal class LogCapture(private val file: File, private val command: List<String>) : Closeable {
    private val lock = Any()
    private val tail = StringBuilder()
    private var cached = ""
    private var dirty = false
    private var bytes = 0L
    private var process: Process? = null
    private var disposed = false
    @Volatile
    private var stopping = false
    @Volatile
    var running = true; private set
    @Volatile
    var status = "Starting"; private set
    val size: Long get() = synchronized(lock) { bytes }
    fun snapshot(): String = synchronized(lock) {
        if (dirty) {
            cached = tail.toString(); dirty = false
        }; cached
    }

    fun start() {
        Thread({
            try {
                val p = synchronized(lock) {
                    if (disposed || stopping) return@Thread
                    ProcessBuilder(command).redirectErrorStream(true).start().also { process = it }
                }
                status = "Capturing"
                var limit = false
                FileOutputStream(file).use { disk ->
                    p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val chars = CharArray(4096)
                        while (!stopping) {
                            val n = reader.read(chars); if (n < 0) break
                            val chunk = String(chars, 0, n)
                            val data = chunk.toByteArray(Charsets.UTF_8)
                            synchronized(lock) {
                                if (bytes + data.size > 16L * 1024 * 1024) {
                                    limit = true
                                } else {
                                    disk.write(data); bytes += data.size; tail.append(chunk); dirty = true
                                    if (tail.length > 100_000) {
                                        val cut = tail.indexOf("\n", tail.length - 80_000)
                                        tail.delete(0, if (cut >= 0) cut + 1 else tail.length - 80_000)
                                    }
                                }
                            }
                            if (limit) {
                                p.destroy(); break
                            }
                        }
                    }
                }
                if (stopping || limit) p.destroy()
                val exit = p.waitFor()
                status = when {
                    limit -> "Stopped: 16 MiB capture limit"; stopping -> "Stopped"; exit == 0 -> "Complete"; else -> "Logcat exited ($exit)"
                }
            } catch (e: Exception) {
                status = if (stopping) "Stopped" else "Capture failed: ${e.message}"
            } finally {
                synchronized(lock) {
                    process?.let { if (it.isAlive) it.destroy() }; process =
                    null; if (disposed) file.delete(); running = false
                }
            }
        }, "terminal-logcat").apply { isDaemon = true; start() }
    }

    fun stop() {
        stopping = true; synchronized(lock) { process?.destroy() }
    }

    fun export(project: String): File = synchronized(lock) {
        check(!disposed) { "Capture closed" }
        exportFile(project, "logcat") { output -> file.copyTo(output, overwrite = true) }
    }

    override fun close() {
        synchronized(lock) { disposed = true; stopping = true; process?.destroy(); if (!running) file.delete() }
    }
}
