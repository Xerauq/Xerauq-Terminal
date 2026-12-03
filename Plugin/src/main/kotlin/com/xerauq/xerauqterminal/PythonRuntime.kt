package com.xerauq.xerauqterminal

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream


internal object PythonRuntime {
    private const val PACKAGE = "com.xerauq.xerauqterminal"
    private const val VERSION = "3.14"

    data class Ready(val executable: File, val home: File, val userBase: File, val temp: File)
    data class Result(val ready: Ready? = null, val problem: String? = null)

    @Suppress("DEPRECATION")
    @Synchronized
    fun prepare(context: Context?, privateHome: File, executable: File?): Result {
        if (executable?.isFile != true || !executable.canExecute()) return Result(problem = "CPython runtime is not bundled in this build.")
        if (context == null) return Result(problem = "Python runtime requires an installed plugin context.")
        return try {
            val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
                ?: error("Unsupported Python ABI")
            val root = File(privateHome, "cpython").apply { check(isDirectory || mkdirs()) }
            val base = "assets/python-runtime/$abi"
            PythonRuntimeCleanup.withApk(context, root, PACKAGE) { apk, installation ->
                val metadata = apk.getEntry("$base.sha256") ?: error("Python asset manifest missing for $abi")
                val digest = apk.getInputStream(metadata).bufferedReader().use { it.readLine() }?.trim().orEmpty()
                check(digest.matches(Regex("[0-9a-f]{64}"))) { "Invalid Python asset manifest" }
                val target = File(root, "$abi-$digest")
                if (!isComplete(target, digest)) {
                    val entry = apk.getEntry("$base.zip") ?: error("Python standard library missing for $abi")
                    val staging = File(root, ".install-$abi-$digest-${android.os.Process.myPid()}")
                    check(!staging.exists() || staging.deleteRecursively())
                    check(staging.mkdir())
                    try {
                        val payload = File(staging, "payload.zip")
                        val sha = MessageDigest.getInstance("SHA-256")
                        apk.getInputStream(entry).use { input ->
                            FileOutputStream(payload).use { output ->
                                val buffer = ByteArray(65536)
                                var total = 0L
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    total += n
                                    check(total <= 128L * 1024 * 1024) { "Python archive too large" }
                                    sha.update(buffer, 0, n); output.write(buffer, 0, n)
                                }
                            }
                        }
                        val actual = sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                        check(actual == digest) { "Python asset checksum mismatch" }
                        val unpacked = File(staging, "home").apply { check(mkdir()) }
                        unpack(payload, unpacked)
                        check(
                            File(
                                unpacked,
                                "lib/python$VERSION/encodings/__init__.py"
                            ).isFile
                        ) { "Incomplete Python standard library" }
                        check(
                            File(
                                unpacked,
                                "lib/python$VERSION/site-packages/pip/__main__.py"
                            ).isFile
                        ) { "Missing pip" }
                        check(
                            File(
                                unpacked,
                                "lib/python$VERSION/site-packages/pip/_vendor/certifi/cacert.pem"
                            ).isFile
                        ) { "Missing TLS certificate bundle" }
                        File(unpacked, ".complete").writeText(digest)
                        // Do not remove an active runtime, even on an interrupted concurrent install.
                        if (target.exists() || !unpacked.renameTo(target)) {
                            check(isComplete(target, digest)) {
                                "Existing runtime is incomplete; repair manually: ${target.absolutePath}"
                            }
                        }
                    } finally {
                        staging.deleteRecursively()
                    }
                }
                val user = File(root, "packages-$VERSION-$abi").apply { check(isDirectory || mkdirs()) }
                val temp = File(root, "tmp").apply { check(isDirectory || mkdirs()) }

                PythonRuntimeCleanup.afterPrepare(
                    context,
                    root,
                    abi,
                    digest,
                    installation,
                    PACKAGE
                )

                Result(Ready(executable, target, user, temp))
            }
        } catch (e: Exception) {
            Result(problem = "Python runtime unavailable: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun isComplete(target: File, digest: String): Boolean =
        File(target, ".complete").let { it.isFile && it.readText() == digest } &&
                File(target, "lib/python$VERSION/encodings/__init__.py").isFile &&
                File(target, "lib/python$VERSION/site-packages/pip/__main__.py").isFile &&
                File(target, "lib/python$VERSION/site-packages/pip/_vendor/certifi/cacert.pem").isFile

    private fun unpack(payload: File, destination: File) {
        val root = destination.canonicalFile.path + File.separator
        var total = 0L
        var count = 0
        ZipInputStream(payload.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                check(++count <= 50000) { "Too many Python archive entries" }
                val path = File(destination, entry.name).canonicalFile
                check(path.path.startsWith(root)) { "Invalid Python archive path" }
                if (entry.isDirectory) check(path.isDirectory || path.mkdirs()) else {
                    check(!path.exists()) { "Duplicate Python archive entry" }
                    check(path.parentFile!!.isDirectory || path.parentFile!!.mkdirs())
                    path.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = zip.read(buffer)
                            if (n < 0) break
                            total += n
                            check(total <= 512L * 1024 * 1024) { "Python runtime exceeds extraction limit" }
                            out.write(buffer, 0, n)
                        }
                    }
                }
                zip.closeEntry()
            }
        }
    }

    fun shellFunctions(result: Result): List<String> {
        val runtime = result.ready ?: return listOf(
            "python() { printf '%s\\n' ${shellQuote(result.problem ?: "CPython runtime is not bundled in this build.")} >&2; return 127; }",
            "python3() { python \"$@\"; }", "pip() { python -m pip \"$@\"; }", "pythoncmd() { python \"$@\"; }"
        )
        val home = shellQuote(runtime.home.absolutePath)
        val exe = shellQuote(runtime.executable.absolutePath)
        val lib = shellQuote(runtime.executable.parentFile!!.absolutePath)
        val user = shellQuote(runtime.userBase.absolutePath)
        val temp = shellQuote(runtime.temp.absolutePath)
        val cert = shellQuote(
            File(
                runtime.home,
                "lib/python$VERSION/site-packages/pip/_vendor/certifi/cacert.pem"
            ).absolutePath
        )
        val modules = shellQuote(File(runtime.home, "lib/ossl-modules").absolutePath)
        val environments = shellQuote(File(runtime.userBase.parentFile!!, "environments-$VERSION").absolutePath)

        return listOf(
            "__xq_venv_root=$environments",
            "__xq_python_base() { XERAUQ_PYTHON_HOME=$home PYTHONHOME=$home PYTHONUSERBASE=$user XERAUQ_VENV_ROOT=$environments PYTHONEXECUTABLE='' __PYVENV_LAUNCHER__='' TMPDIR=$temp LD_LIBRARY_PATH=$lib SSL_CERT_FILE=$cert OPENSSL_MODULES=$modules PIP_USER=1 PIP_ONLY_BINARY=:all: PIP_DISABLE_PIP_VERSION_CHECK=1 $exe \"$@\"; }",
            $$"""__xq_python_exec() {
                if [ -z "${__xq_venv-}" ]; then __xq_python_base "$@"; return $?; fi
                [ -f "$__xq_venv/.xerauq-venv" ] && [ -f "$__xq_venv/pyvenv.cfg" ] || { printf '%s\n' 'Active environment missing; run deactivate.' >&2; return 1; }
                XERAUQ_PYTHON_HOME=$$home PYTHONHOME=$$home PYTHONUSERBASE=$$user PYTHONEXECUTABLE="$__xq_venv/bin/python" __PYVENV_LAUNCHER__='' VIRTUAL_ENV="$__xq_venv" PYTHONNOUSERSITE=1 TMPDIR=$$temp LD_LIBRARY_PATH=$$lib SSL_CERT_FILE=$$cert OPENSSL_MODULES=$$modules PIP_USER=0 PIP_REQUIRE_VIRTUALENV=1 PIP_ONLY_BINARY=:all: PIP_DISABLE_PIP_VERSION_CHECK=1 $$exe "$@"
            }""".trimIndent(),
            PythonEnvironments.shellFunctions(),
        ) + PythonPackageCommands.shellFunctions()
    }
}
