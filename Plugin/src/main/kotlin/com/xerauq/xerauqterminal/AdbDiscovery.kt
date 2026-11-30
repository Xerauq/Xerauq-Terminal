package com.xerauq.xerauqterminal

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.io.Closeable

internal data class AdbService(val name: String, val kind: String, val host: String, val port: Int) {
    val address: String get() = if (host.contains(':')) "[$host]:$port" else "$host:$port"
}

@Suppress("DEPRECATION")
internal class AdbDiscovery(
    context: Context,
    private val kinds: Set<String> = setOf("Pair", "Connect"),
    private val update: (List<AdbService>, String) -> Unit
) : Closeable {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val found = linkedMapOf<String, AdbService>()
    private val active = mutableSetOf<String>()
    private val pending = java.util.ArrayDeque<Pair<String, NsdServiceInfo>>()
    private var resolving = false
    private var closed = false
    private var notice = "Searching for wireless ADB services…"
    private fun post(block: () -> Unit) {
        main.post { if (!closed) block() }
    }

    private fun publish() = update(found.values.sortedWith(compareBy({ it.kind }, { it.name })), notice)
    private fun key(kind: String, info: NsdServiceInfo) = "$kind:${info.serviceName}"
    fun start() {
        if (closed) return
        val manager = nsd ?: run { notice = "Android NSD unavailable. Enter the endpoint manually."; publish(); return }
        listOf("Pair" to "_adb-tls-pairing._tcp.", "Connect" to "_adb-tls-connect._tcp.").filter { it.first in kinds }
            .forEach { (kind, type) ->
                val listener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(serviceType: String) {
                        post { publish() }
                    }

                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                        post { notice = "$kind discovery failed ($errorCode). Use manual entry."; publish() }
                    }

                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onServiceFound(info: NsdServiceInfo) {
                        post {
                            val k = key(kind, info)
                            if (active.add(k)) {
                                pending.addLast(kind to info); resolveNext()
                            }
                        }
                    }

                    override fun onServiceLost(info: NsdServiceInfo) {
                        post {
                            val k = key(kind, info); active.remove(k); found.remove(k)
                            pending.removeAll { key(it.first, it.second) == k }; publish()
                        }
                    }
                }
                try {
                    manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener); listeners.add(listener)
                } catch (e: Exception) {
                    notice = "$kind discovery unavailable: ${e.message ?: e.javaClass.simpleName}"; publish()
                }
            }
        publish()
    }

    private fun resolveNext() {
        if (closed || resolving || pending.isEmpty()) return
        val manager = nsd ?: return
        val (kind, info) = pending.removeFirst()
        val k = key(kind, info)
        if (k !in active) {
            resolveNext(); return
        }
        resolving = true
        try {
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    post {
                        active.remove(k); resolving = false; notice =
                        "A service could not be resolved ($errorCode). Refresh or enter manually."; publish(); resolveNext()
                    }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    post {
                        val host = serviceInfo.host?.hostAddress
                        if (k in active && !host.isNullOrBlank() && serviceInfo.port in 1..65535) {
                            found[k] = AdbService(serviceInfo.serviceName, kind, host, serviceInfo.port)
                            notice = "Select the service for your own device. Pairing and connection ports differ."
                        }
                        resolving = false; publish(); resolveNext()
                    }
                }
            })
        } catch (e: Exception) {
            active.remove(k); resolving = false; notice = "Resolve failed: ${e.message}"; publish(); resolveNext()
        }
    }

    override fun close() {
        closed = true
        listeners.forEach { runCatching { nsd?.stopServiceDiscovery(it) } }
        listeners.clear(); pending.clear(); active.clear(); found.clear()
    }
}
