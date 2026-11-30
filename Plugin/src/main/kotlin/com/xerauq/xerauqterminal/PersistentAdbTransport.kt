package com.xerauq.xerauqterminal

import com.flyfishxu.kadb.Kadb
import java.io.Closeable


internal class PersistentAdbTransport : Closeable {
    internal class Lease(val key: String, val client: Kadb) {
        internal var invalid = false
        internal val owner = Thread.currentThread()
        internal var interruptedByPool = false
    }

    private var selected: String? = null
    private var idle: Lease? = null
    private val active = mutableSetOf<Lease>()
    private var closed = false

    @Synchronized
    fun select(key: String?) {
        if (closed || selected == key) return
        selected = key
        discardAll()
    }

    @Synchronized
    private fun discardAll() {
        idle?.let { closeClient(it) }; idle = null
        active.forEach { closeClient(it, interruptOwner = true) }
    }

    private fun closeClient(lease: Lease, interruptOwner: Boolean = false) {
        lease.invalid = true

        if (interruptOwner && !lease.interruptedByPool) {
            lease.interruptedByPool = true
            lease.owner.interrupt()
        }
        runCatching { lease.client.close() }
    }

    @Synchronized
    fun hasHealthyIdle(key: String): Boolean = !closed && selected == key &&
            idle?.let { !it.invalid && runCatching { it.client.connectionCheck() }.getOrDefault(false) } == true

    fun acquire(key: String, cancel: Cancellation, idleOnly: Boolean = false, create: () -> Kadb): Lease? {
        val lease = synchronized(this) {
            if (closed || selected != key || cancel.cancelled || (idleOnly && active.isNotEmpty())) return null
            val old = idle
            idle = null
            val next =
                if (old != null && !old.invalid && runCatching { old.client.connectionCheck() }.getOrDefault(false)) Lease(
                    key,
                    old.client
                )
                else {
                    old?.let { closeClient(it) }; Lease(key, create())
                }
            active.add(next)
            next
        }

        cancel.onCancel { invalidate(lease) }
        return lease
    }

    @Synchronized
    fun valid(lease: Lease): Boolean = !closed && selected == lease.key && lease in active && !lease.invalid
    @Synchronized
    fun invalidate(lease: Lease) {
        if (lease in active && !lease.invalid) closeClient(lease, interruptOwner = true)
    }

    @Synchronized
    fun release(lease: Lease, reusable: Boolean) {
        if (!active.remove(lease)) return
        if (reusable && !closed && selected == lease.key && !lease.invalid && idle == null &&
            runCatching { lease.client.connectionCheck() }.getOrDefault(false)
        ) {
            idle = Lease(lease.key, lease.client)
        } else closeClient(lease)

        if (lease.interruptedByPool && Thread.currentThread() === lease.owner) Thread.interrupted()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true; selected = null; discardAll()
    }
}
