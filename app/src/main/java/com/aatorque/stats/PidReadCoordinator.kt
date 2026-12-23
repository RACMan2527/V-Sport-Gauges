package com.aatorque.stats

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * One admitted physical acquisition per exact PID and configured interval.
 * Supplemental batches reserve only available per-PID slots and leave regular
 * gauge work alone. No global lock spans IPC, and gauges can skip a busy slot.
 */
internal class PidReadCoordinator<T> {
    data class Access<T>(val value: T, val acquired: Boolean)
    private data class Completed<T>(val source: Any, val generation: Long?,
        val connection: Long, val recovery: Long, val trip: Boolean, val started: Long,
        val result: Access<T>)
    private class Slot<T> {
        val lock = ReentrantLock()
        @Volatile var completed: Completed<T>? = null
    }
    private val slots = ConcurrentHashMap<String, Slot<T>>()

    private fun reusable(slot: Slot<T>, source: Any, generation: Long?, connection: Long,
                         recovery: Long, trip: Boolean, arrived: Long, now: Long,
                         period: Long): Access<T>? {
        val previous = slot.completed ?: return null
        return previous.result.takeIf { previous.source == source && previous.generation == generation &&
            previous.connection == connection && previous.recovery == recovery && previous.trip == trip &&
            arrived - previous.started < period && now >= previous.started }
    }

    fun read(pid: String, source: Any, generation: Long?, connectionEpoch: Long,
             recoveryEpoch: Long, tripSnapshot: Boolean, periodMs: Long,
             clock: () -> Long, onBusy: (() -> T)? = null,
             acquire: (Long) -> T): Access<T> {
        val slot = slots.computeIfAbsent(pid) { Slot() }
        val arrived = clock()
        fun previous(now: Long) = reusable(slot, source, generation, connectionEpoch,
            recoveryEpoch, tripSnapshot, arrived, now, periodMs)
        if (onBusy != null) {
            if (!slot.lock.tryLock()) return previous(clock()) ?: Access(onBusy(), false)
        } else slot.lock.lock()
        try {
            val now = clock()
            previous(now)?.let { return it }
            val value = acquire(now)
            slot.completed = Completed(source, generation, connectionEpoch, recoveryEpoch,
                tripSnapshot, now, Access(value, false))
            return Access(value, true)
        } finally { slot.lock.unlock() }
    }

    /**
     * A supplemental batch cannot block behind gauge or fuel reads. Only the selected
     * due PIDs are passed to transport. Publish the associated results into the same
     * slots so a newly due gauge does not repeat an already completed request.
     */
    fun tryGroup(ids: List<String>, source: Any, generation: Long?, connection: Long,
                 recovery: Long, periodMs: Long, clock: () -> Long,
                 eligible: (String) -> Boolean,
                 acquire: (List<String>, Long) -> Map<String, T>): Int {
        val held = LinkedHashMap<String, Slot<T>>()
        try {
            for (pid in ids) {
                if (pid in held || !eligible(pid)) continue
                val slot = slots.computeIfAbsent(pid) { Slot() }
                if (!slot.lock.tryLock()) continue
                var retained = false
                try {
                    val now = clock()
                    if (eligible(pid) && reusable(slot, source, generation, connection,
                            recovery, false, now, now, periodMs) == null) {
                        held[pid] = slot
                        retained = true
                    }
                } finally { if (!retained) slot.lock.unlock() }
            }
            if (held.isEmpty()) return 0
            val started = clock()
            val result = acquire(held.keys.toList(), started)
            for ((pid, slot) in held) {
                if (result.containsKey(pid)) slot.completed = Completed(source, generation, connection,
                    recovery, false, started, Access(result.getValue(pid), false))
            }
            return held.size
        } finally { held.values.forEach { it.lock.unlock() } }
    }

    // Demand transitions do not wait for an in-flight Binder call. A retired slot
    // cannot repopulate the map when its old acquisition eventually completes.
    fun retain(ids: Set<String>) {
        slots.keys.forEach { pid -> if (pid !in ids) slots.remove(pid) }
    }
}
