package com.xerauq.xerauqterminal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.usb.KadbUsb
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit


internal class AdbUsbDevices {
    private val active = mutableSetOf<String>()
    private val clients = mutableMapOf<String, Kadb>()
    private val idle = mutableMapOf<String, Kadb>()
    private var closed = false
    private var generation = 0L
    private fun context() = TerminalHost.adbContext() ?: error("USB host context is not available")
    private fun manager(context: Context) =
        context.getSystemService(UsbManager::class.java) ?: error("USB host is not supported")

    fun id(device: UsbDevice) = "usb:${device.deviceName}"
    fun devices(): List<UsbDevice> {
        val devices = TerminalHost.adbContext()
            ?.let { c -> c.getSystemService(UsbManager::class.java)?.let { KadbUsb.devices(it) } } ?: emptyList()
        val attached = devices.map(::id).toSet()
        val stale = synchronized(this) {
            idle.keys.filter { it !in attached || idle[it]?.connectionCheck() != true }.mapNotNull { idle.remove(it) }
        }
        stale.forEach { runCatching { it.close() } }
        return devices
    }

    fun state(device: UsbDevice): String {
        if (!manager(context()).hasPermission(device)) return "permission-required"
        return synchronized(this) { if (id(device) in active) "busy" else "available" }
    }

    @Suppress("DEPRECATION")
    private fun authorize(
        context: Context,
        manager: UsbManager,
        device: UsbDevice,
        cancel: Cancellation,
        out: ToolOutput
    ) {
        if (manager.hasPermission(device)) return
        val action = "${context.packageName}.xerauq.USB_PERMISSION.${UUID.randomUUID()}"
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) latch.countDown()
            }
        }
        val filter = IntentFilter(action)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        val pending = PendingIntent.getBroadcast(
            context,
            0,
            Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE
        )
        try {
            out.print("Approve Android's USB access dialog, then authorize USB debugging on the target device.\n")
            manager.requestPermission(device, pending)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (!cancel.cancelled && !manager.hasPermission(device) && System.nanoTime() < deadline) {
                if (latch.await(200, TimeUnit.MILLISECONDS)) break
                check(manager.deviceList.containsKey(device.deviceName)) { "USB device detached" }
            }
            check(!cancel.cancelled && manager.hasPermission(device)) { "USB permission denied, cancelled or timed out" }
        } finally {
            pending.cancel(); context.unregisterReceiver(receiver)
        }
    }

    fun <T> use(
        device: UsbDevice,
        out: ToolOutput,
        cancel: Cancellation,
        requestPermission: Boolean = true,
        block: (Kadb) -> T
    ): T {
        val key = id(device)
        val (previous, expectedGeneration) = synchronized(this) {
            check(!closed); check(active.add(key)) { "USB device is busy: $key" }; idle.remove(
            key
        ) to generation
        }
        var client: Kadb? = previous
        var valid = false
        val token = Any()
        try {
            val context = context();
            val manager = manager(context)
            if (requestPermission) authorize(context, manager, device, cancel, out)
            else check(manager.hasPermission(device)) { "USB permission required" }
            check(!cancel.cancelled)
            if (client?.connectionCheck() != true) {
                client?.close(); client = KadbUsb.create(context, device)
            }
            val current = checkNotNull(client)
            synchronized(this) {
                check(!closed && generation == expectedGeneration) { "USB connection was disconnected" }; clients[key] =
                current; leases[key] = token
            }
            cancel.onCancel {
                synchronized(this) {
                    if (leases[key] === token) {
                        leases.remove(key); current.close()
                    }
                }
            }
            check(!cancel.cancelled)
            valid = true
            val result = block(current)
            return result
        } finally {
            synchronized(this) {
                val owns = leases[key] === token
                if (owns) leases.remove(key)
                clients.remove(key); active.remove(key)
                val current = client
                if (current != null && owns && !closed && valid && !cancel.cancelled && current.hasReverseMappings()) idle[key] =
                    current
                else runCatching { current?.close() }
            }
        }
    }

    private val leases = mutableMapOf<String, Any>()
    fun disconnect() {
        val snapshot = synchronized(this) {
            generation++; leases.clear(); (clients.values + idle.values).distinct().also { idle.clear() }
        }
        snapshot.forEach { runCatching { it.close() } }
    }

    fun close() {
        synchronized(this) { closed = true }; disconnect()
    }
}
