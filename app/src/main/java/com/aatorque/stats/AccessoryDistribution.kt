package com.aatorque.stats

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Two independent accessory publishers. No ECU reads, dashboard demand, or gauge code.
 * Snapshot generation/derivation runs off the GATT and UI callbacks. The source timestamp
 * remains the actual packet/read timestamp, never the publication time. */
internal object AccessoryDistribution {
    const val PERIOD_MS = 1_000L
    enum class Source {
        TIRE, LEVEL;
        fun owns(pid: String): Boolean = when (this) {
            TIRE -> TireLincPids.isTrailer(pid)
            LEVEL -> LevelMatePids.isLevelMate(pid)
        }
    }

    data class Snapshot(val source: Source, val values: Map<String, AccessoryValue>) {
        fun value(pid: String) = values[pid]
        companion object {
            fun tires(samples: Map<String, TireLincData.Reading>): Snapshot = Snapshot(Source.TIRE,
                TireLincPids.definitions.mapNotNull { def ->
                    val pid = VirtualPid.PREFIX + def.id
                    TireLincPids.value(pid, samples)?.let { pid to AccessoryValue(it.number, it.text, it.sourceTimes) }
                }.toMap())
            fun level(sample: LevelMateData.Snapshot): Snapshot = Snapshot(Source.LEVEL,
                LevelMatePids.definitions.mapNotNull { def ->
                    val pid = VirtualPid.PREFIX + def.id
                    LevelMatePids.value(pid, sample)?.let { pid to it }
                }.toMap())
        }
    }

    private val executor = Executors.newScheduledThreadPool(2) { task ->
        Thread(task, "accessory-distribution").apply { isDaemon = true }
    }
    private val tasks = mutableMapOf<Source, ScheduledFuture<*>>()
    private val generations = mutableMapOf<Source, Long>()
    private val latest = mutableMapOf<Source, Snapshot>()
    private val subscribers = mutableSetOf<(Snapshot) -> Unit>()

    // Listeners must enqueue delivery, not process or render on this worker.
    @Synchronized fun subscribe(listener: (Snapshot) -> Unit): () -> Unit {
        subscribers.add(listener)
        Source.values().forEach { source -> listener(latest[source] ?: Snapshot(source, emptyMap())) }
        return { synchronized(this) { subscribers.remove(listener) } }
    }

    @Synchronized fun start(source: Source, snapshot: () -> Snapshot) {
        tasks.remove(source)?.cancel(false)
        val generation = (generations[source] ?: 0L) + 1L
        generations[source] = generation
        tasks[source] = executor.scheduleAtFixedRate({
            // A failed tick never exports a fabricated reading or stops subsequent ticks.
            val next = runCatching { snapshot() }.getOrElse { Snapshot(source, emptyMap()) }
            synchronized(this) {
                if (generations[source] == generation) publish(next)
            }
        }, 0L, PERIOD_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized fun stop(source: Source) {
        generations[source] = (generations[source] ?: 0L) + 1L
        tasks.remove(source)?.cancel(false)
        publish(Snapshot(source, emptyMap()))
    }

    private fun publish(snapshot: Snapshot) {
        latest[snapshot.source] = snapshot
        subscribers.toList().forEach { listener -> runCatching { listener(snapshot) } }
    }
}
