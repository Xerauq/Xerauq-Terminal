package com.xerauq.xerauqterminal

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Dependency-free tools using Android/JDK APIs. */
internal object TerminalUtilities {
    private const val MAX_ENTRIES = 10_000
    private const val MAX_BYTES = 512L * 1024 * 1024
    private const val MAX_DEPTH = 64
    private const val ZIP_USAGE = "Usage: xq zip ARCHIVE.zip SOURCE... [--exclude DIRECTORY_NAME]... [-- SOURCE...]"
    private const val ZIP_HELP = "$ZIP_USAGE\n" +
            "Exclude nested directories by exact, case-sensitive name (repeat --exclude for multiple names).\n" +
            "Use --exclude=NAME or --exclude NAME; use -- before literal source paths starting with '-'.\n" +
            "Explicit source roots and regular files are not excluded. Existing archives are never overwritten.\n"
    val suggestions = listOf(
        "xq help",
        "xq tree",
        "xq hash sha256 ",
        "xq zip ",
        "xq unzip ",
        "xq fetch ",
        "xq base64 ",
        "xq json ",
        "xq jq ",
        "xq http ",
        "xq sqlite ",
        "xq convert "
    )
    private val help = """Xerauq command utilities (experimental)
        |xq tree [DIRECTORY] [DEPTH]             List directories (default depth 3, max 20).
        |xq hash sha256|sha512|sha1|md5 FILE...  Compute file checksums.
        |xq zip ARCHIVE.zip SOURCE... [--exclude DIRECTORY_NAME]...  Create a new ZIP; no overwrite.
        |  --exclude build                     Skip nested directories named build; repeat for more names.
        |  xq zip --help                       Show ZIP usage and exclusion rules.
        |xq unzip ARCHIVE.zip NEW_DIRECTORY     Extract into a new directory; no overwrite.
        |xq fetch HTTP(S)_URL NEW_FILE           Download to a new file; no overwrite.
        |xq base64 encode|decode INPUT OUTPUT    Convert a file to/from standard Base64.
        |xq json INPUT [NEW_FILE]                 Validate and pretty-print JSON (2 MiB input).
        |xq jq [-r] [-c] QUERY [FILE|-]          Limited jq-style JSON query (paths, [], keys, length, type, pipes).
        |xq http [OPTIONS] URL                  HTTP(S) requests; xq http --help for methods, headers and output.
        |xq sqlite [--write] DATABASE [SQL]      Read-only by default; interactive SQL or one statement.
        |xq convert FORMAT INPUT OUTPUT         gzip/gunzip, hex/unhex, CSV/JSON, text encodings.
        |Advanced utilities use the bundled Python runtime; each supports --help.
        |ZIP creation: no fixed entry count or byte-size limit; maximum recursion depth 64.
|Extraction: maximum 10,000 entries and 512 MiB.
|Transfers and conversions: 512 MiB where applicable.
        |Existing Android utilities are not replaced. MD5 and SHA-1 are for legacy checksums only.
        |""".trimMargin()

    fun run(cwd: File, args: List<String>, out: ToolOutput, cancel: Cancellation): Int {
        if (!TerminalUpgradeFlags.COMMAND_UTILITIES) {
            out.error("Xerauq utilities disabled.\n"); return 127
        }
        fun path(value: String): Path =
            (if (File(value).isAbsolute) File(value) else File(cwd, value)).toPath().toAbsolutePath().normalize()
        return try {
            checkActive(cancel)
            when (args.firstOrNull()) {
                null, "help", "--help" -> out.print(help)
                "tree" -> {
                    require(args.size <= 3) { "Usage: xq tree [DIRECTORY] [DEPTH]" }
                    val depth =
                        args.getOrNull(2)?.toIntOrNull() ?: if (args.size == 3) error("Depth must be an integer") else 3
                    require(depth in 0..20) { "Depth must be 0–20" }
                    tree(path(args.getOrElse(1) { "." }), depth, out, cancel)
                }

                "hash" -> {
                    require(args.size >= 3) { "Usage: xq hash sha256|sha512|sha1|md5 FILE..." }
                    val algorithm = when (args[1].lowercase()) {
                        "sha256" -> "SHA-256"; "sha512" -> "SHA-512"; "sha1" -> "SHA-1"; "md5" -> "MD5"
                        else -> error("Unsupported hash algorithm")
                    }
                    for (name in args.drop(2)) {
                        val file = path(name)
                        require(Files.isRegularFile(file)) { "Not a regular file: ${safe(name)}" }
                        val digest = MessageDigest.getInstance(algorithm)
                        Files.newInputStream(file).use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                checkActive(cancel)
                                val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n)
                            }
                        }
                        out.print(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } + "  " + safe(
                            name
                        ) + "\n")
                    }
                }

                "zip" -> {
                    if (args.size == 2 && args[1] == "--help") {
                        out.print(ZIP_HELP)
                    } else {
                        require(args.size >= 3) { ZIP_USAGE }
                        val sources = ArrayList<Path>()
                        val excludedDirectories = HashSet<String>()
                        var literalSources = false
                        var index = 2
                        while (index < args.size) {
                            checkActive(cancel)
                            val arg = args[index++]
                            when {
                                literalSources -> sources.add(path(arg))
                                arg == "--" -> literalSources = true
                                arg == "--exclude" || arg.startsWith("--exclude=") -> {
                                    val name = if (arg == "--exclude") {
                                        require(index < args.size && !args[index].startsWith("-")) {
                                            "--exclude requires a directory name; use --exclude=NAME for names starting with '-'"
                                        }
                                        args[index++]
                                    } else arg.substringAfter('=')
                                    require(
                                        name.isNotBlank() && name != "." && name != ".." &&
                                                '/' !in name && '\\' !in name && name.none(Char::isISOControl)
                                    ) {
                                        "--exclude requires a single directory name, not a path"
                                    }
                                    excludedDirectories.add(name)
                                }

                                arg.startsWith("-") && arg != "-" -> error("Unknown ZIP option: ${safe(arg)}. $ZIP_USAGE")
                                else -> sources.add(path(arg))
                            }
                        }
                        require(sources.isNotEmpty()) { ZIP_USAGE }
                        zip(path(args[1]), sources, excludedDirectories, cancel)
                        out.print("ZIP created: ${safe(args[1])}\n")
                    }
                }

                "unzip" -> {
                    require(args.size == 3) { "Usage: xq unzip ARCHIVE.zip NEW_DIRECTORY" }
                    unzip(path(args[1]), path(args[2]), cancel)
                    out.print("Extracted to: ${safe(args[2])}\n")
                }

                "fetch" -> {
                    require(args.size == 3) { "Usage: xq fetch HTTP(S)_URL NEW_FILE" }
                    fetch(args[1], path(args[2]), cancel)
                    out.print("Downloaded: ${safe(args[2])}\n")
                }

                "json" -> {
                    require(args.size in 2..3) { "Usage: xq json INPUT [NEW_FILE]" }
                    val source = path(args[1]); require(Files.isRegularFile(source)) { "Input must be a regular file" }
                    require(Files.size(source) <= TerminalJsonFormatter.MAX_INPUT) { "JSON exceeds 2 MiB input limit" }
                    val buffer = java.io.ByteArrayOutputStream()
                    Files.newInputStream(source)
                        .use { copy(it, buffer, cancel, TerminalJsonFormatter.MAX_INPUT.toLong()) }
                    val decoded =
                        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(buffer.toByteArray())).toString()
                    val formatted = TerminalJsonFormatter.pretty(decoded, cancel)
                    if (args.size == 3) {
                        newFile(path(args[2]), cancel) { Files.write(it, formatted.toByteArray(Charsets.UTF_8)) }
                        out.print("Saved: ${safe(args[2])}\n")
                    } else {
                        require(formatted.length <= 60_000) { "Use an output file for JSON longer than 60,000 characters" }
                        out.print(formatted)
                    }
                }

                "base64" -> {
                    require(
                        args.size == 4 && args[1] in listOf(
                            "encode",
                            "decode"
                        )
                    ) { "Usage: xq base64 encode|decode INPUT OUTPUT" }
                    val source = path(args[2]); require(Files.isRegularFile(source)) { "Input must be a regular file" }
                    require(Files.size(source) <= MAX_BYTES) { "Input exceeds 512 MiB" }
                    if (args[1] == "encode") require(Files.size(source) <= MAX_BYTES / 4 * 3) { "Encoded output would exceed 512 MiB" }
                    newFile(path(args[3]), cancel) { temp ->
                        Files.newInputStream(source).use { input ->
                            Files.newOutputStream(temp).use { output ->
                                if (args[1] == "encode") Base64.getEncoder().wrap(output)
                                    .use { copy(input, it, cancel, MAX_BYTES / 4 * 3) }
                                else Base64.getDecoder().wrap(input).use { copy(it, output, cancel) }
                            }
                        }
                    }
                    out.print("Saved: ${safe(args[3])}\n")
                }

                else -> {
                    out.error("Unknown utility. Run xq help.\n"); return 2
                }
            }
            0
        } catch (e: Exception) {
            if (!cancel.cancelled) out.error("xq: ${safe(e.message ?: e.javaClass.simpleName)}\n")
            if (cancel.cancelled) 130 else 1
        }
    }

    private fun safe(value: String) = value.map { if (it.isISOControl()) '?' else it }.joinToString("")
    private fun checkActive(cancel: Cancellation) {
        if (cancel.cancelled || Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Cancelled")
    }

    private fun exists(path: Path) = Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    private fun directory(path: Path) = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
    private fun children(path: Path): List<Path> = Files.newDirectoryStream(path).use { stream ->
        val entries = ArrayList<Path>()
        for (child in stream) {
            require(entries.size < MAX_ENTRIES) { "Directory exceeds entry limit" }; entries.add(child)
        }
        entries.sortedBy { it.fileName.toString() }
    }

    private fun tree(root: Path, depth: Int, out: ToolOutput, cancel: Cancellation) {
        require(directory(root)) { "Not a directory (symbolic links are not followed)" }
        var count = 0
        out.print(safe(root.toString()) + "\n")
        fun visit(dir: Path, prefix: String, level: Int) {
            if (level >= depth) return
            val items = children(dir)
            for ((index, child) in items.withIndex()) {
                checkActive(cancel); require(++count <= MAX_ENTRIES) { "Tree exceeds $MAX_ENTRIES entries; use a smaller depth" }
                val last = index == items.lastIndex
                val isDir = directory(child)
                out.print(
                    prefix + (if (last) "└── " else "├── ") + safe(child.fileName.toString()) + (if (isDir) "/" else if (Files.isSymbolicLink(
                            child
                        )
                    ) " [link]" else "") + "\n"
                )
                if (isDir) visit(child, prefix + (if (last) "    " else "│   "), level + 1)
            }
        }
        visit(root, "", 0)
    }

    private fun copy(input: InputStream, output: OutputStream, cancel: Cancellation, limit: Long = MAX_BYTES): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            checkActive(cancel)
            val n = input.read(buffer); if (n < 0) break
            total += n; require(total <= limit) { "Data exceeds configured size limit" }
            output.write(buffer, 0, n)
        }
        return total
    }

    private fun newFile(target: Path, cancel: Cancellation, write: (Path) -> Unit) {
        require(!exists(target)) { "Destination already exists" }
        val parent = target.parent ?: error("Destination has no parent directory")
        require(Files.isDirectory(parent)) { "Destination parent must exist" }
        val temp = Files.createTempFile(parent, ".xerauq-", ".tmp")
        try {
            write(temp); checkActive(cancel); Files.move(temp, target)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun zip(target: Path, sources: List<Path>, excludedDirectories: Set<String>, cancel: Cancellation) {
        val names = HashSet<String>()
        val targetReal = target.parent.toRealPath().resolve(target.fileName)
        for (source in sources) {
            require(source.fileName != null && !Files.isSymbolicLink(source)) { "Root paths and symbolic links are not supported" }
            require(exists(source)) { "Source does not exist: ${safe(source.toString())}" }
            if (directory(source)) require(!targetReal.startsWith(source.toRealPath())) { "Archive cannot be created inside its own source" }
        }
        newFile(target, cancel) { temp ->
            ZipOutputStream(Files.newOutputStream(temp).buffered()).use { zip ->
                fun add(path: Path, name: String, depth: Int) {
                    checkActive(cancel)
                    require(depth <= MAX_DEPTH) { "Archive exceeds directory depth limit" }
                    require(!Files.isSymbolicLink(path)) { "Symbolic links are not archived: ${safe(name)}" }
                    require(
                        '\\' !in name && name.split('/')
                            .none { it == "." || it == ".." }) { "Unsafe archive entry name" }
                    require(names.add(name)) { "Duplicate archive entry: ${safe(name)}" }
                    val isDir = directory(path)
                    require(
                        isDir || Files.isRegularFile(
                            path,
                            LinkOption.NOFOLLOW_LINKS
                        )
                    ) { "Unsupported file type: ${safe(name)}" }
                    zip.putNextEntry(ZipEntry(name + if (isDir) "/" else ""))
                    if (!isDir) Files.newInputStream(path).use {
                        copy(it, zip, cancel, Long.MAX_VALUE)
                    }
                    zip.closeEntry()
                    if (isDir) {
                        Files.newDirectoryStream(path).use { stream ->
                            for (child in stream) {
                                checkActive(cancel)
                                if (child.fileName.toString() in excludedDirectories && directory(child)) continue
                                add(child, "$name/${child.fileName}", depth + 1)
                            }
                        }
                    }
                }
                for (source in sources) add(source, source.fileName.toString(), 0)
            }
        }
    }

    private fun unzip(archive: Path, target: Path, cancel: Cancellation) {
        require(Files.isRegularFile(archive) && Files.size(archive) <= MAX_BYTES) { "ZIP must be a regular file no larger than 512 MiB" }
        require(!exists(target)) { "Destination already exists; choose a new directory" }
        val parent = target.parent ?: error("Destination has no parent")
        require(Files.isDirectory(parent)) { "Destination parent must exist" }
        val temp = Files.createTempDirectory(parent, ".xerauq-unzip-")
        var count = 0
        var total = 0L
        val names = HashSet<Path>()
        try {
            // ZipFile validates the central directory; ZipInputStream alone accepts some invalid inputs.
            java.util.zip.ZipFile(archive.toFile()).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    checkActive(cancel)
                    val entry = entries.nextElement()
                    require(++count <= MAX_ENTRIES) { "Archive exceeds entry limit" }
                    val parts = entry.name.trimEnd('/').split('/')
                    require(parts.size <= MAX_DEPTH && parts.none {
                        it.isEmpty() || it == "." || it == ".." || ':' in it || '\\' in it || it.any(
                            Char::isISOControl
                        )
                    }) { "Unsafe ZIP entry: ${safe(entry.name)}" }
                    val output = temp.resolve(parts.joinToString("/")).normalize()
                    require(output.startsWith(temp) && output != temp && names.add(output)) { "Duplicate or unsafe ZIP entry" }
                    if (entry.isDirectory) {
                        Files.createDirectories(output); continue
                    }
                    Files.createDirectories(output.parent)
                    val crc = java.util.zip.CRC32()
                    zip.getInputStream(entry).use { raw ->
                        val input = java.util.zip.CheckedInputStream(raw, crc)
                        Files.newOutputStream(
                            output,
                            java.nio.file.StandardOpenOption.CREATE_NEW,
                            java.nio.file.StandardOpenOption.WRITE
                        ).use { file ->
                            val written = copy(input, file, cancel, MAX_BYTES - total); total += written
                            require(entry.size == written && entry.crc == crc.value) { "ZIP entry failed integrity check" }
                        }
                    }
                }
            }
            checkActive(cancel); Files.move(temp, target)
        } finally {
            if (exists(temp)) temp.toFile().deleteRecursively()
        }
    }

    private fun fetch(address: String, target: Path, cancel: Cancellation) {
        var url = URI(address).toURL()

        require(
            url.protocol in listOf("http", "https") &&
                    url.userInfo == null &&
                    url.host.isNotBlank()
        ) { "Use an HTTP(S) URL without embedded credentials" }

        newFile(target, cancel) { temp ->
            for (attempt in 0..5) {
                checkActive(cancel)

                val connection = url.openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 10_000
                connection.setRequestProperty("Accept-Encoding", "identity")

                cancel.onCancel { connection.disconnect() }

                try {
                    checkActive(cancel)
                    val code = connection.responseCode

                    if (code in listOf(301, 302, 303, 307, 308)) {
                        require(attempt < 5) { "Too many redirects" }

                        val next = url.toURI().resolve(
                            connection.getHeaderField("Location")
                                ?: error("Redirect has no destination")
                        ).toURL()

                        require(
                            next.protocol in listOf("http", "https") &&
                                    next.userInfo == null &&
                                    next.host.isNotBlank() &&
                                    !(url.protocol == "https" && next.protocol != "https")
                        ) { "Unsafe redirect" }

                        url = next
                        continue
                    }

                    require(code in 200..299 && code != 206) {
                        "HTTP $code"
                    }

                    val expected = connection.contentLengthLong

                    require(expected <= MAX_BYTES) {
                        "Download exceeds 512 MiB"
                    }

                    connection.inputStream.use { input ->
                        Files.newOutputStream(temp).use { output ->
                            val size = copy(input, output, cancel)

                            require(expected < 0 || size == expected) {
                                "Incomplete download"
                            }
                        }
                    }

                    return@newFile
                } finally {
                    connection.disconnect()
                }
            }

            error("Too many redirects")
        }
    }
}
