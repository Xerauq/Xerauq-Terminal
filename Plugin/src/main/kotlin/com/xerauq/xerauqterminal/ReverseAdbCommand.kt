package com.xerauq.xerauqterminal

import com.flyfishxu.kadb.Kadb
import java.io.Closeable

internal object ReverseAdbCommand {
    private fun port(text: String, allowZero: Boolean = false): Int {
        require(
            text.startsWith("tcp:") && text.drop(4).matches(Regex("[0-9]{1,5}"))
        ) { "Only tcp:PORT endpoints are supported" }
        val value = text.drop(4).toInt()
        require(value in (if (allowZero) 0 else 1)..65535) { "Invalid TCP port" }
        return value
    }

    fun run(adb: Kadb, args: List<String>, out: ToolOutput, cancel: Cancellation): Int {
        if (cancel.cancelled) return 130
        when {
            args == listOf("--list") -> {
                val list = adb.reverseList(); if (!cancel.cancelled) out.print(list)
            }

            args == listOf("--remove-all") -> adb.reverseRemoveAll()
            args.size == 2 && args[0] == "--remove" -> adb.reverseRemove(port(args[1]))
            else -> {
                val noRebind = args.firstOrNull() == "--no-rebind"
                val endpoints = if (noRebind) args.drop(1) else args
                require(endpoints.size == 2) { "Usage: adb reverse [--no-rebind] tcp:DEVICE_PORT tcp:HOST_PORT | --list | --remove tcp:PORT | --remove-all" }
                val devicePort = port(endpoints[0], allowZero = true)
                val resolved = adb.reverseTcp(devicePort, port(endpoints[1]), noRebind)
                if (devicePort == 0 && !cancel.cancelled) out.print("$resolved\n")
            }
        }
        return if (cancel.cancelled) 130 else 0
    }
}

internal class ReverseAdbClients : Closeable {
    private class Entry(val client: Kadb) {
        var token: Any? = null
    }

    private val entries = mutableMapOf<String, Entry>()
    private var closed = false

    fun <T> use(key: String, cancel: Cancellation, create: () -> Kadb, block: (Kadb) -> T): T {
        val token = Any()
        val entry = synchronized(this) {
            check(!closed && !cancel.cancelled) { "ADB reverse cancelled or closed" }
            val previous = entries[key]
            check(previous?.token == null) { "ADB reverse command already running for $key" }
            val chosen = if (previous != null && previous.client.connectionCheck()) previous else {
                previous?.client?.close()
                Entry(create()).also { entries[key] = it }
            }
            chosen.token = token
            chosen
        }
        cancel.onCancel {
            synchronized(this) {
                if (entries[key] === entry && entry.token === token) {
                    entries.remove(key); entry.client.close()
                }
            }
        }
        try {
            check(!cancel.cancelled); return block(entry.client)
        } finally {
            synchronized(this) {
                if (entries[key] === entry && entry.token === token) {
                    entry.token = null
                    if (cancel.cancelled || !entry.client.hasReverseMappings()) {
                        entries.remove(key); entry.client.close()
                    }
                }
            }
        }
    }

    fun disconnect(key: String?) {
        val snapshot = synchronized(this) {
            if (key == null) entries.values.toList().also { entries.clear() } else listOfNotNull(entries.remove(key))
        }
        snapshot.forEach { runCatching { it.client.close() } }
    }

    override fun close() {
        synchronized(this) { closed = true }; disconnect(null)
    }
}
