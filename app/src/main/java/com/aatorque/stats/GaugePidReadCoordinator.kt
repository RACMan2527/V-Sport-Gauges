package com.aatorque.stats

import java.util.concurrent.ConcurrentHashMap

/**
 * One admitted gauge acquisition per exact PID and configured polling interval.
 * Different PID IDs retain independent workers; no global lock spans Torque IPC.
 * The existing gauge timers trigger the read or reuse its result during migration.
 */
internal class GaugePidReadCoordinator<T> {
    data class Access<T>(val value: T, val acquired: Boolean)
    private class Slot<T> {
        var source: Any? = null
        var generation: Long? = null
        var connectionEpoch = Long.MIN_VALUE
        var recoveryEpoch = Long.MIN_VALUE
        var tripSnapshot = false
        var started = Long.MIN_VALUE
        var result: Access<T>? = null
    }
    private val slots = ConcurrentHashMap<String, Slot<T>>()

    fun read(pid: String, source: Any, generation: Long?, connectionEpoch: Long,
             recoveryEpoch: Long, tripSnapshot: Boolean, periodMs: Long,
             clock: () -> Long, acquire: (Long) -> T): Access<T> {
        val slot = slots.computeIfAbsent(pid) { Slot() }
        val arrived = clock()
        return synchronized(slot) {
            val now = clock()
            val previous = slot.result
            if (previous != null && slot.source == source && slot.generation == generation &&
                slot.connectionEpoch == connectionEpoch && slot.recoveryEpoch == recoveryEpoch &&
                slot.tripSnapshot == tripSnapshot && arrived - slot.started < periodMs && now >= slot.started) {
                previous
            } else {
                val value = acquire(now)
                slot.source = source
                slot.generation = generation
                slot.connectionEpoch = connectionEpoch
                slot.recoveryEpoch = recoveryEpoch
                slot.tripSnapshot = tripSnapshot
                slot.started = now
                slot.result = Access(value, false)
                Access(value, true)
            }
        }
    }

    // Demand transitions do not wait for an in-flight Binder call. A retired slot
    // cannot repopulate the map when its old acquisition eventually completes.
    fun retain(ids: Set<String>) {
        slots.keys.forEach { pid -> if (pid !in ids) slots.remove(pid) }
    }
}
