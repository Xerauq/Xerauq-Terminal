
package com.xerauq.xerauqterminal

import android.content.Context
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipFile

internal object PythonRuntimeCleanup {
    private const val TAG = "XerauqPythonCleanup"

    data class Installation(val sourceDir: String, val updated: Long)

    @Suppress("DEPRECATION")
    private fun installed(context: Context, packageName: String): Installation {
        val info = context.packageManager.getPackageInfo(packageName, 0)
        val path = info.applicationInfo?.sourceDir ?: error("Python APK unavailable")
        return Installation(path, info.lastUpdateTime)
    }

    fun <T> withApk(
        context: Context,
        root: File,
        packageName: String,
        action: (ZipFile, Installation) -> T
    ): T = synchronized(root.canonicalPath.intern()) {
        RandomAccessFile(File(root, ".runtime.lock"), "rw").use { file ->
            file.channel.lock().use {
                val installation = installed(context, packageName)
                ZipFile(installation.sourceDir).use { apk -> action(apk, installation) }
            }
        }
    }

    fun afterPrepare(
        context: Context,
        root: File,
        abi: String,
        digest: String,
        installation: Installation,
        packageName: String
    ) {
        try {
            val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
            if (boot < 0 || installed(context, packageName) != installation) return

            val state = AtomicFile(File(root, ".runtime-cleanup-state"))
            val previous = try {
                state.readFully().toString(Charsets.UTF_8).trimEnd('\n').split('\n')
            } catch (_: IOException) {
                emptyList()
            }
            val identity = listOf(installation.sourceDir, installation.updated.toString(), digest)
            val previousBoot = previous.firstOrNull()?.toIntOrNull()
            val sameInstallation = previous.drop(1) == identity

            if (sameInstallation && previousBoot == boot) return

            if (sameInstallation && previousBoot != null && boot > previousBoot) {
                reclaim(context, root, abi, digest, installation, packageName)
            }

            val record = (listOf(boot.toString()) + identity).joinToString("\n", postfix = "\n")
            val output = state.startWrite()
            try {
                output.write(record.toByteArray(Charsets.UTF_8))
                state.finishWrite(output)
            } catch (e: Exception) {
                state.failWrite(output)
                throw e
            }
        } catch (e: Exception) {
            Log.w(TAG, "Runtime cleanup deferred", e)
        }
    }

    private fun reclaim(
        context: Context,
        root: File,
        abi: String,
        digest: String,
        installation: Installation,
        packageName: String
    ) {
        val runtime = Regex("${Regex.escape(abi)}-([0-9a-f]{64})")
        val retired = Regex("\\.retired-${Regex.escape(abi)}-([0-9a-f]{64})")
        val children = root.listFiles()?.sortedBy { it.name } ?: return

        for (child in children) {
            if (installed(context, packageName) != installation) return
            val path = child.toPath()
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
            val old = runtime.matchEntire(child.name)
            val pending = retired.matchEntire(child.name)
            val oldDigest = (old ?: pending)?.groupValues?.get(1) ?: continue
            if (oldDigest == digest) continue

            try {
                if (pending != null) {
                    deleteTree(path)
                    continue
                }
                val marker = path.resolve(".complete")
                if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) ||
                    Files.size(marker) != 64L ||
                    String(Files.readAllBytes(marker), Charsets.US_ASCII) != oldDigest) continue

                val destination = root.toPath().resolve(".retired-${child.name}")
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) continue
                Files.move(path, destination, StandardCopyOption.ATOMIC_MOVE)
                deleteTree(destination)
            } catch (e: Exception) {
                Log.w(TAG, "Could not reclaim ${child.name}", e)
            }
        }
    }

    private fun deleteTree(path: Path) {
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
}
