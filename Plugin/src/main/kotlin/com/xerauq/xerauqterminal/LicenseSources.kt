package com.xerauq.xerauqterminal

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection

internal data class LicenseSource(
    val label: String,
    val filename: String,
    val provider: String,
    val url: String,
    val minBytes: Int,
    val required: List<String>,
    val fallbackUrls: List<String> = emptyList(),
    val extractHeader: Boolean = false
)

internal data class LicenseFetchResult(val text: String, val url: String)

internal object LicenseSources {
    val all = listOf(
        LicenseSource(
            "Apache License 2.0", "apache-2.0.txt", "Apache Software Foundation",
            "https://www.apache.org/licenses/LICENSE-2.0.txt", 9000,
            listOf(
                "Apache License",
                "Version 2.0, January 2004",
                "END OF TERMS AND CONDITIONS",
                "limitations under the License."
            )
        ),
        LicenseSource(
            "GNU General Public License v3", "gpl-3.0.txt", "Free Software Foundation",
            "https://ftp.gnu.org/pub/gnu/Licenses/gpl-3.0.txt", 30000,
            listOf(
                "GNU GENERAL PUBLIC LICENSE",
                "Version 3, 29 June 2007",
                "END OF TERMS AND CONDITIONS",
                "why-not-lgpl.html"
            ),
            fallbackUrls = listOf("https://www.gnu.org/licenses/gpl-3.0.txt")
        ),
        LicenseSource(
            "Eclipse Distribution License 1.0 — JGit", "jgit-edl-1.0.txt", "Eclipse JGit · installed release tag",
            "https://raw.githubusercontent.com/eclipse-jgit/jgit/v6.10.1.202505221210-r/LICENSE", 1300,
            listOf(
                "Eclipse Distribution License v1.0",
                "Redistribution and use",
                "ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."
            )
        ),
        LicenseSource(
            "CodeAssist SPI linking exception", "codeassist-license-exception.txt", "CodeAssist · upstream main branch",
            "https://raw.githubusercontent.com/tyron12233/CodeAssist/main/LICENSE-EXCEPTION", 1200,
            listOf(
                "CodeAssist plugin SPI linking exception",
                "Classpath-exception-2.0",
                "delete this exception statement from your version."
            )
        ),
        LicenseSource(
            "SLF4J API — MIT", "slf4j-mit.txt", "SLF4J · 1.7.36",
            "https://raw.githubusercontent.com/qos-ch/slf4j/v_1.7.36/LICENSE.txt", 850,
            listOf("QOS.ch Sarl (Switzerland)", "Permission is hereby granted", "OTHER DEALINGS IN THE SOFTWARE.")
        ),
        LicenseSource(
            "Bouncy Castle — license", "bouncycastle-license.txt", "Bouncy Castle · 1.86",
            "https://raw.githubusercontent.com/bcgit/bc-java/r1rv86/LICENSE.md", 850,
            listOf(
                "The Legion of the Bouncy Castle Inc.",
                "Permission is hereby granted",
                "OTHER DEALINGS IN THE SOFTWARE."
            )
        ),
        LicenseSource(
            "Apache Commons Codec — NOTICE", "commons-codec-notice.txt", "Apache Commons Codec · 1.17.0",
            "https://raw.githubusercontent.com/apache/commons-codec/rel/commons-codec-1.17.0/NOTICE.txt", 130,
            listOf(
                "Apache Commons Codec",
                "Copyright 2002-2024 The Apache Software Foundation",
                "This product includes software developed at"
            )
        ),
        LicenseSource(
            "JGit SHA-1 UbcCheck — MIT",
            "jgit-ubc-mit.txt",
            "Eclipse JGit · release source header",
            "https://raw.githubusercontent.com/eclipse-jgit/jgit/v6.10.1.202505221210-r/org.eclipse.jgit/src/org/eclipse/jgit/util/sha1/UbcCheck.java",
            1000,
            listOf("Marc Stevens", "Dan Shumow", "Permission is hereby granted", "OTHER DEALINGS IN THE SOFTWARE."),
            extractHeader = true
        ),
        LicenseSource(
            "Ed25519 Elisabeth — MIT", "ed25519-elisabeth-license.txt", "Cryptography Cafe · 0.1.0",
            "https://raw.githubusercontent.com/cryptography-cafe/ed25519-elisabeth/v0.1.0/LICENSE", 850,
            listOf("Jack Grigg", "Permission is hereby granted", "OTHER DEALINGS IN THE SOFTWARE.")
        ),
        LicenseSource(
            "Curve25519 Elisabeth — licenses", "curve25519-elisabeth-license.txt", "Cryptography Cafe · 0.1.0",
            "https://raw.githubusercontent.com/cryptography-cafe/curve25519-elisabeth/v0.1.0/LICENSE", 2300,
            listOf("Jack Grigg", "CC0 1.0", "Isis Agora Lovecruft", "ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.")
        ),
        LicenseSource(
            "CC0 1.0 Universal", "cc0-1.0.txt", "Creative Commons",
            "https://creativecommons.org/publicdomain/zero/1.0/legalcode.txt", 5500,
            listOf("CC0 1.0 Universal", "Statement of Purpose", "this CC0 or use of the Work.")
        ),
        LicenseSource(
            "BoringSSL — license", "boringssl-0.20261105.0.txt", "BoringSSL · 0.20261105.0",
            "https://raw.githubusercontent.com/google/boringssl/0.20261105.0/LICENSE", 9000,
            listOf("Apache License", "Version 2.0, January 2004", "END OF TERMS AND CONDITIONS")
        ),
        LicenseSource(
            "JSch — BSD-style license", "jsch-license.txt", "JSch · 2.28.8",
            "https://raw.githubusercontent.com/mwiede/jsch/jsch-2.28.8/LICENSE.txt", 1200,
            listOf(
                "Copyright (c) 2002-2015 Atsuhiko Yamanaka, JCraft,Inc.",
                "Redistribution and use in source and binary forms",
                "EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."
            )
        ),
        LicenseSource(
            "JSch JZlib — BSD-style license", "jsch-jzlib-license.txt", "JSch · 2.28.8",
            "https://raw.githubusercontent.com/mwiede/jsch/jsch-2.28.8/LICENSE.JZlib.txt", 1200,
            listOf(
                "Copyright (c) 2000-2011 ymnk, JCraft,Inc.",
                "Redistribution and use in source and binary forms",
                "EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE."
            )
        ),
        LicenseSource(
            "JSch jBCrypt — ISC license", "jsch-jbcrypt-license.txt", "JSch · 2.28.8",
            "https://raw.githubusercontent.com/mwiede/jsch/jsch-2.28.8/LICENSE.jBCrypt.txt", 650,
            listOf(
                "Copyright (c) 2006 Damien Miller",
                "Permission to use, copy, modify, and distribute",
                "USE OR PERFORMANCE OF THIS SOFTWARE."
            )
        ),
        LicenseSource(
            "CPython 3.14.10 — license", "LICENSE.txt", "Python Software Foundation · 3.14.10",
            "https://raw.githubusercontent.com/python/cpython/v3.14.10/LICENSE", 9000,
            listOf(
                "PYTHON SOFTWARE FOUNDATION LICENSE VERSION 2",
                "Copyright (c) 2001 Python Software Foundation; All Rights Reserved",
                "BEOPEN.COM LICENSE AGREEMENT FOR PYTHON 2.0",
                "CNRI LICENSE AGREEMENT FOR PYTHON 1.6.1",
                "CWI LICENSE AGREEMENT FOR PYTHON 0.9.0 THROUGH 1.2",
                "ZERO-CLAUSE BSD LICENSE FOR CODE IN THE PYTHON DOCUMENTATION",
                "PERFORMANCE OF THIS SOFTWARE."
            )
        )
    )
    private const val MAX_BYTES = 256 * 1024
    fun normalized(value: String): String = value.replace(Regex("\\s+"), " ").trim()

    fun validate(source: LicenseSource, value: String, bytes: Int): Boolean {
        if (bytes !in source.minBytes..MAX_BYTES || value.contains('\u0000')) return false
        val clean = value.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (clean.startsWith("<")) return false
        val flat = normalized(clean)
        return source.required.all { flat.contains(it) }
    }

    fun extract(source: LicenseSource, value: String): String? {
        if (!source.extractHeader) return value
        val clean = value.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        if (!clean.startsWith("/*")) return null
        val end = clean.indexOf("*/", 2)
        if (end < 0) return null
        return clean.substring(2, end).lineSequence()
            .map { it.trimStart().removePrefix("*").removePrefix(" ").trimEnd() }
            .joinToString("\n").trim() + "\n"
    }

    fun fetch(source: LicenseSource): LicenseFetchResult? {
        for (url in listOf(source.url) + source.fallbackUrls) {
            if (Thread.currentThread().isInterrupted) return null
            val text = fetchUrl(source, url) ?: continue
            return LicenseFetchResult(text, url)
        }
        return null
    }

    private fun fetchUrl(source: LicenseSource, url: String): String? {
        var connection: HttpsURLConnection? = null
        return try {
            val conn = URI.create(url).toURL().openConnection() as HttpsURLConnection
            connection = conn
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Accept", "text/plain")
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (conn.responseCode != 200) return null
            val type = conn.contentType.orEmpty().substringBefore(';').trim().lowercase()
            if (type != "text/plain" && type != "application/octet-stream") return null
            val declared = conn.contentLength
            if (declared > MAX_BYTES) return null
            val output = ByteArrayOutputStream()
            val deadline = System.nanoTime() + 12_000_000_000L
            conn.inputStream.use { input ->
                val buffer = ByteArray(4096)
                while (true) {
                    if (Thread.currentThread().isInterrupted || System.nanoTime() > deadline) return null
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_BYTES) return null
                    output.write(buffer, 0, count)
                }
            }
            val bytes = output.toByteArray()
            if (declared >= 0 && bytes.size != declared) return null
            val value = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            val extracted = extract(source, value) ?: return null
            if (validate(source, extracted, extracted.toByteArray(Charsets.UTF_8).size)) extracted else null
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
