package com.xerauq.xerauqterminal

import com.flyfishxu.kadb.Kadb
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

internal object AdvancedAdbFiles {
    private const val TYPE = 0xF000
    private const val DIRECTORY = 0x4000
    private const val REGULAR = 0x8000
    private fun checkActive(cancel: Cancellation) {
        if (cancel.cancelled) throw CancellationException("ADB command cancelled")
    }

    private fun kind(adb: Kadb, path: String): Int = try {
        adb.openSync().use { it.lstat(path).mode and TYPE }
    } catch (failure: IOException) {

        when (failure.message) {
            "lstat failed with error code: 2" -> 0
            "Sync lstat failed: unknown error" -> {
                val quoted = shellQuote(path)
                val absent = adb.shell("test ! -e $quoted && test ! -L $quoted")
                if (absent.exitCode == 0) 0 else throw failure
            }

            else -> throw failure
        }
    }

    private fun localKind(file: File): Int = when {
        Files.isDirectory(file.toPath(), NOFOLLOW_LINKS) -> DIRECTORY
        Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) -> REGULAR
        Files.exists(file.toPath(), NOFOLLOW_LINKS) -> -1
        else -> 0
    }

    private fun childName(name: String): String {
        require(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name) { "Unsafe directory entry: $name" }
        return name
    }

    private fun remoteChild(parent: String, name: String) = parent.trimEnd('/') + "/" + childName(name)
    private fun remoteName(path: String) = childName(path.trimEnd('/').substringAfterLast('/'))
    private fun rejectOverlap(adb: Kadb, local: File, remote: String, sameDevice: Boolean) {
        if (!sameDevice) return
        val absolute = if (remote.startsWith('/')) remote else {
            val pwd = adb.shell("pwd")
            check(pwd.exitCode == 0 && pwd.output.trim().startsWith('/')) { "Cannot resolve remote working directory" }
            pwd.output.trim().trimEnd('/') + "/" + remote
        }

        val a = local.canonicalFile.toPath()
        val b = File(absolute).canonicalFile.toPath()
        require(!a.startsWith(b) && !b.startsWith(a)) { "Source and destination overlap on this device: $local / $remote" }
    }

    private fun mkdir(adb: Kadb, path: String) {
        val type = kind(adb, path)
        require(type == 0 || type == DIRECTORY) { "Not a remote directory: $path" }
        if (type == 0) {
            val result = adb.shell("mkdir -p -- ${shellQuote(path)}")
            check(result.exitCode == 0) { "Cannot create $path: ${result.errorOutput}" }
        }
        check(kind(adb, path) == DIRECTORY) { "Remote directory unavailable: $path" }
    }

    private fun ensureDirectory(file: File) {
        val type = localKind(file)
        require(type == 0 || type == DIRECTORY) { "Not a local directory: $file" }
        if (type == 0) check(file.mkdirs() || localKind(file) == DIRECTORY) { "Cannot create $file" }
    }

    fun push(
        adb: Kadb,
        source: File,
        remote: String,
        out: ToolOutput,
        cancel: Cancellation,
        sameDevice: Boolean = false
    ) {
        val sourceType = localKind(source)
        require(sourceType == DIRECTORY || sourceType == REGULAR) { "Source must be a regular file or directory (not a symlink): $source" }
        require(remote.isNotBlank()) { "Missing remote path" }
        val base = remote.trimEnd('/').ifEmpty { "/" }
        val baseType = kind(adb, base)
        val isDirectory =
            baseType == DIRECTORY || (baseType != 0 && adb.shell("test -d ${shellQuote(base)}").exitCode == 0)
        val target = if (isDirectory) remoteChild(base, source.canonicalFile.name) else base
        if (remote.endsWith('/') && !isDirectory && sourceType == REGULAR) error("Remote destination directory does not exist: $remote")
        rejectOverlap(adb, source, target, sameDevice)
        var files = 0L;
        var directories = 0L
        fun visit(file: File, path: String, depth: Int) {
            checkActive(cancel); require(depth <= 128) { "Directory depth exceeds 128" }
            when (localKind(file)) {
                DIRECTORY -> {
                    val children = file.listFiles() ?: error("Cannot list $file")
                    mkdir(adb, path); directories++
                    for (child in children.sortedBy { it.name }) visit(child, remoteChild(path, child.name), depth + 1)
                }

                REGULAR -> {
                    val type = kind(adb, path)
                    require(type == 0 || type == REGULAR) { "Refusing to replace non-regular remote entry: $path" }
                    adb.push(file, path); checkActive(cancel); files++
                }

                else -> error("Unsupported local entry (symlink or special file): $file")
            }
        }
        visit(source, target, 0)
        out.print("Pushed $files file(s), $directories directories to $target\n")
    }

    private fun download(adb: Kadb, remote: String, target: File, cancel: Cancellation, validateZip: Boolean = false) {
        checkActive(cancel)
        val parent = target.absoluteFile.parentFile ?: error("Invalid destination: $target")
        require(parent.isDirectory) { "Destination parent does not exist: $parent" }
        val type = localKind(target)
        require(type == 0 || (!validateZip && type == REGULAR)) { "Refusing to replace destination: $target" }
        val temp = File.createTempFile(".xerauq-adb-", ".part", parent)
        try {
            adb.pull(temp, remote); checkActive(cancel)
            if (validateZip) ZipFile(temp).use { check(it.size() > 0) { "Empty bug report ZIP" } }
            checkActive(cancel)
            if (validateZip) Files.move(temp.toPath(), target.toPath())
            else {
                require(localKind(target) in listOf(0, REGULAR)) { "Destination changed: $target" }
                Files.move(temp.toPath(), target.toPath(), REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    fun pull(
        adb: Kadb,
        remote: String,
        destination: File,
        out: ToolOutput,
        cancel: Cancellation,
        sameDevice: Boolean = false
    ) {
        require(remote.isNotBlank()) { "Missing remote path" }
        val source = remote.trimEnd('/').ifEmpty { "/" }
        val target = if (localKind(destination) == DIRECTORY) File(destination, remoteName(source)) else destination
        rejectOverlap(adb, target, source, sameDevice)
        var files = 0L;
        var directories = 0L
        fun visit(path: String, file: File, depth: Int) {
            checkActive(cancel); require(depth <= 128) { "Directory depth exceeds 128" }
            when (kind(adb, path)) {
                DIRECTORY -> {
                    ensureDirectory(file); directories++
                    val children = adb.openSync().use { it.list(path) }
                    for (entry in children) {
                        if (entry.name == "." || entry.name == "..") continue
                        check(entry.errorCode == null || entry.errorCode == 0) { "Cannot read remote entry: ${entry.name}" }
                        val name = childName(entry.name)
                        visit(remoteChild(path, name), File(file, name), depth + 1)
                    }
                }

                REGULAR -> {
                    download(adb, path, file, cancel); files++
                }

                else -> error("Unsupported or missing remote entry (symlinks are not followed): $path")
            }
        }
        visit(source, target, 0)
        out.print("Pulled $files file(s), $directories directories to $target\n")
    }

    fun bugreport(adb: Kadb, cwd: File, args: List<String>, out: ToolOutput, cancel: Cancellation) {
        require(args.size <= 1) { "Usage: adb bugreport [FILE.zip|DIRECTORY]" }
        val requested = args.firstOrNull()?.let { File(it).let { f -> if (f.isAbsolute) f else File(cwd, it) } } ?: cwd
        val directory = requested.isDirectory
        if (!directory) {
            require(localKind(requested) == 0) { "Destination already exists: $requested" }
            require(requested.absoluteFile.parentFile?.isDirectory == true) { "Destination parent does not exist" }
        }
        out.print("Generating bug report on device. Reports may contain private data.\n")
        val result = adb.shell("bugreportz")
        checkActive(cancel)
        check(result.exitCode == 0) { "bugreportz failed: ${result.allOutput}" }
        val lines = result.output.lineSequence().map { it.trimEnd('\r') }.toList()
        check(lines.none { it.startsWith("FAIL:") }) { "bugreportz failed: ${result.output}" }
        val path = lines.filter { it.startsWith("OK:") }.singleOrNull()?.removePrefix("OK:")
            ?: error("Device did not return a completed bug report ZIP: ${result.output}")
        require(
            path.startsWith('/') && path.endsWith(
                ".zip",
                ignoreCase = true
            )
        ) { "Invalid bug report path returned by device" }
        val target = if (directory) File(requested, remoteName(path)) else requested
        download(adb, path, target, cancel, validateZip = true)
        out.print("Bug report saved to $target\n")
    }
}
