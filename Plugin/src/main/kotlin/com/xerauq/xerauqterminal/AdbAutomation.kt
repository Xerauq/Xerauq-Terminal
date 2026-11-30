package com.xerauq.xerauqterminal

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference


internal object AdbAutomation {
    @Volatile
    private var app: Context? = null
    fun attach(context: Context) {
        app = context.applicationContext
    }

    fun localAddresses(): Set<String> = runCatching {
        val result = mutableSetOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1")
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces != null && interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp) continue
            val ips = iface.inetAddresses
            while (ips.hasMoreElements()) ips.nextElement().hostAddress?.let { result.add(it.substringBefore('%')) }
        }
        result.toSet()
    }.getOrDefault(setOf("127.0.0.1", "::1", "0:0:0:0:0:0:0:1"))

    fun isLocal(host: String) = host.substringBefore('%') in localAddresses()


    fun find(kind: String, cancel: Cancellation, exclude: String? = null, timeoutMs: Long = 6500): AdbService? {
        val context = app ?: return null
        check(Looper.myLooper() != Looper.getMainLooper()) { "Discovery must run on a worker thread." }
        if (cancel.cancelled) return null
        val addresses = localAddresses()
        val handler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val snapshot = AtomicReference<List<AdbService>>(emptyList())
        var discovery: AdbDiscovery? = null
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        handler.post {
            if (!finished.get()) {
                discovery = AdbDiscovery(context, setOf(kind)) { services, _ ->
                    snapshot.set(services.filter { it.kind == kind && it.host.substringBefore('%') in addresses && it.address != exclude })
                }.also { it.start() }
            }
        }
        try {
            var last = emptyList<String>()
            var unchangedSince = SystemClock.elapsedRealtime()
            while (!cancel.cancelled && SystemClock.elapsedRealtime() < deadline) {
                val choices = snapshot.get().distinctBy { it.address }
                val keys = choices.map { it.address }.sorted()
                val now = SystemClock.elapsedRealtime()
                if (keys != last) {
                    last = keys; unchangedSince = now
                }
                if (choices.size == 1 && now - unchangedSince >= 700 && isLocal(choices[0].host)) return choices[0]
                Thread.sleep(100)
            }
            if (cancel.cancelled) return null
            return snapshot.get().distinctBy { it.address }.singleOrNull()?.takeIf { isLocal(it.host) }
        } finally {
            finished.set(true)
            handler.post { discovery?.close(); discovery = null }
        }
    }
}
