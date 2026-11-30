package com.xerauq.xerauqterminal

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Properties


internal data class RemoteForward(val remote: Boolean, val listen: Int, val target: String, val port: Int) {
    fun validate() {
        require(listen in 1..65535 && port in 1..65535) { "Ports must be 1–65535." }
        require(target.isNotBlank() && target.length <= 253 && target.none { it.isWhitespace() || it.isISOControl() || it in "@/\\[]" }) { "Invalid destination host." }
    }
    override fun toString() = "${if (remote) "Remote" else "Local"} 127.0.0.1:$listen → $target:$port"
}
internal object RemoteTools {
    private fun directory(home: File, name: String) = File(home, name).apply {
        check(isDirectory || mkdirs()) { "Cannot create private directory." }
        check(setReadable(false, false) && setWritable(false, false) && setExecutable(false, false) &&
            setReadable(true, true) && setWritable(true, true) && setExecutable(true, true)) { "Cannot restrict directory permissions." }
    }
    private fun name(value: String): String {
        require(value.matches(Regex("[A-Za-z0-9][A-Za-z0-9 _.-]{0,63}")) && !value.endsWith(".")) { "Use 1–64 letters, numbers, spaces, dots, underscores or hyphens." }
        return value
    }
    @Synchronized fun saveProfile(home: File, label: String, seed: RemoteSeed) {
        val dir = directory(home, "ssh-profiles")
        val dst = File(dir, name(label) + ".properties")
        require(RemoteSyntax.validFingerprint(seed.fingerprint) && seed.algorithm in RemoteSyntax.algorithms && seed.port.toIntOrNull()?.let { it in 1..65535 } == true) { "Invalid connection profile." }
        require(seed.host.isNotBlank() && seed.host.length <= 253 && seed.host.none { it.isWhitespace() || it.isISOControl() || it in "@/\\[]" } &&
            seed.user.isNotBlank() && seed.user.length <= 256 && seed.user.none { it.isISOControl() } && seed.keyPath.none { it.isISOControl() }) { "Invalid connection details." }
        require(!dst.exists()) { "Profile already exists. Delete it before replacing its trusted fingerprint." }
        val props = Properties().apply {
            setProperty("sftp", seed.sftp.toString()); setProperty("host", seed.host); setProperty("port", seed.port)
            setProperty("user", seed.user); setProperty("fingerprint", seed.fingerprint); setProperty("algorithm", seed.algorithm); setProperty("keyPath", seed.keyPath)
        }
        val tmp = File.createTempFile("profile-", ".tmp", dir)
        try { tmp.outputStream().use { props.store(it, null) }; Files.move(tmp.toPath(), dst.toPath()) } finally { tmp.delete() }
    }
    @Synchronized fun profiles(home: File): List<Pair<String, RemoteSeed>> = directory(home, "ssh-profiles").listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".properties") }.sortedBy { it.name }.mapNotNull { file ->
        runCatching {
            val p = Properties().apply { file.inputStream().use { load(it) } }
            file.name.removeSuffix(".properties") to RemoteSeed(p.getProperty("sftp").toBoolean(), p.getProperty("user"), p.getProperty("host"), p.getProperty("port"), p.getProperty("fingerprint"), p.getProperty("algorithm"), p.getProperty("keyPath", ""))
        }.getOrNull()
    }
    @Synchronized fun deleteProfile(home: File, label: String) { check(File(directory(home, "ssh-profiles"), name(label) + ".properties").delete()) { "Could not delete profile." } }
    data class Generated(val path: String, val publicKey: String, val fingerprint: String)
    fun keys(home: File): List<Generated> = directory(home, "ssh-keys").listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }.sortedBy { it.name }.mapNotNull { dir ->
        runCatching {
            val key = File(dir, "id_ed25519"); require(key.isFile)
            val pub = File(dir, "id_ed25519.pub").readText().trim()
            Generated(key.absolutePath, pub, RemoteSyntax.fingerprint(java.util.Base64.getDecoder().decode(pub.split(' ')[1])))
        }.getOrNull()
    }
    @Synchronized fun generate(home: File, label: String, passphrase: ByteArray): Generated {
        var staging: File? = null
        var pair: KeyPair? = null
        try {
            require(passphrase.isNotEmpty()) { "A passphrase is required to protect the private key." }
            val root = directory(home, "ssh-keys"); val destination = File(root, name(label))
            require(!destination.exists()) { "A key with that name already exists." }
            val stage = Files.createTempDirectory(root.toPath(), ".key-").toFile(); staging = stage
            JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
            val k = KeyPair.genKeyPair(JSch(), KeyPair.ED25519); pair = k
            val privateKey = File(stage, "id_ed25519"); val publicKey = File(stage, "id_ed25519.pub")
            Files.newOutputStream(privateKey.toPath(), StandardOpenOption.CREATE_NEW).use { k.writeOpenSSHv1PrivateKey(it, passphrase, 64) }
            check(privateKey.setReadable(false, false) && privateKey.setWritable(false, false) && privateKey.setReadable(true, true) && privateKey.setWritable(true, true)) { "Cannot restrict private key permissions." }
            publicKey.outputStream().use { k.writePublicKey(it, "Xerauq-${label}") }
            val pub = publicKey.readText().trim()
            val fp = RemoteSyntax.fingerprint(k.publicKeyBlob)
            val verify = KeyPair.load(JSch(), privateKey.absolutePath)
            try { check(verify.isEncrypted && verify.decrypt(passphrase) && RemoteSyntax.fingerprint(verify.publicKeyBlob) == fp) { "Generated key verification failed." } } finally { verify.dispose() }
            Files.move(stage.toPath(), destination.toPath())
            return Generated(File(destination, privateKey.name).absolutePath, pub, fp)
        } finally { pair?.dispose(); passphrase.fill(0); staging?.deleteRecursively() }
    }
}
