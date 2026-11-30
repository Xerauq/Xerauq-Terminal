package com.xerauq.xerauqterminal

import java.io.File
import java.io.DataInputStream
import java.util.zip.ZipFile


internal object DependencyDoctor {
    private const val MAX_MAJOR = 67 // Java 23 / ASM 9.7
    internal fun inspect(jar: File, cancelled: () -> Boolean = { false }): Pair<Int, String?> {
        var highest = 0;
        var example: String? = null
        ZipFile(jar).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements() && !cancelled()) {
                val e = entries.nextElement()
                if (e.isDirectory || !e.name.endsWith(".class")) continue
                DataInputStream(zip.getInputStream(e)).use { input ->
                    if (input.readInt() == 0xCAFEBABE.toInt()) {
                        input.readUnsignedShort()
                        val major = input.readUnsignedShort()
                        if (major > highest) {
                            highest = major; example = e.name
                        }
                    }
                }
            }
        }
        return highest to example
    }

    fun run(cwd: File, args: List<String>, out: ToolOutput, cancel: Cancellation): Int {
        require(args.size <= 1) { "Usage: terminal_doctor [JAR_OR_DIRECTORY]" }
        val projectParent = generateSequence(cwd.canonicalFile) { it.parentFile }.firstOrNull { it.name == "projects" }
        val root = args.firstOrNull()?.let { File(it).let { f -> if (f.isAbsolute) f else File(cwd, it) } }
            ?: projectParent?.parentFile?.let { File(it, ".platform/caches/resolved-deps") }
            ?: error("Cannot locate CodeAssist dependency cache. Pass a JAR or directory explicitly.")
        require(root.exists()) { "Path not found: $root" }
        out.print("Bytecode preflight (ASM 9.7 / Java 23 ceiling)\nScanning $root\nReports possible incompatibility, including multi-release entries; cached JARs may not belong to the current build.\n")
        val jars = if (root.isFile) sequenceOf(root) else root.walkTopDown().maxDepth(14)
            .filter { it.isFile && it.extension.equals("jar", true) }
        var count = 0;
        var bad = 0;
        var errors = 0
        for (jar in jars) {
            if (cancel.cancelled) return 130
            if (count >= 2000) {
                out.print("Stopped at 2000 JAR limit; pass a narrower directory.\n"); break
            }
            count++
            try {
                val (major, example) = inspect(jar) { cancel.cancelled }
                if (major > MAX_MAJOR) {
                    bad++; out.print("Java ${major - 44} (major $major): $jar\n  $example\n")
                }
            } catch (e: Exception) {
                errors++; out.error("Could not read $jar: ${e.message}\n")
            }
        }
        if (cancel.cancelled) return 130
        out.print("Scanned $count JAR(s); $bad above threshold; $errors unreadable. This is not an APK compatibility guarantee.\n")
        return if (bad > 0 || errors > 0) 1 else 0
    }
}
