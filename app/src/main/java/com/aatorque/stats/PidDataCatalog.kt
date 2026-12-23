package com.aatorque.stats

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Collections

/**
 * Diagnostic history only. Mutable primitive counters are protected by the
 * enclosing PidDataStore lock. Repeated valid tokens do not update source-interval aggregates.
 * No live readings, session state, polling settings or recommendations persist.
 */
internal class PidDataCatalog {
    data class Summary(
        val name: String? = null,
        val unit: String? = null,
        val sourceObservations: Long = 0,
        val intervalCount: Long = 0,
        val intervalTotalMs: Double = 0.0,
        val lastObservedWallMs: Long = 0,
        val invalidIncidents: Long = 0,
        val missingIncidents: Long = 0,
        val unresponsiveIncidents: Long = 0,
        val transportAttempts: Long = 0,
        val transportResponses: Long = 0,
        val valueIpcTotalMs: Double = 0.0
    ) {
        val meanSourceIntervalMs: Double? get() =
            if (intervalCount > 0) intervalTotalMs / intervalCount else null

        val meanValueIpcMs: Double? get() = if (transportAttempts > 0) valueIpcTotalMs / transportAttempts else null

        /** Combine persisted baseline and this process's cumulative observations. */
        fun plus(delta: Summary): Summary = Summary(
            delta.name ?: name, delta.unit ?: unit,
            sourceObservations + delta.sourceObservations,
            intervalCount + delta.intervalCount, intervalTotalMs + delta.intervalTotalMs,
            maxOf(lastObservedWallMs, delta.lastObservedWallMs),
            invalidIncidents + delta.invalidIncidents, missingIncidents + delta.missingIncidents,
            unresponsiveIncidents + delta.unresponsiveIncidents,
            transportAttempts + delta.transportAttempts, transportResponses + delta.transportResponses,
            valueIpcTotalMs + delta.valueIpcTotalMs
        )
    }

    private class Counter {
        var name: String? = null
        var unit: String? = null
        var observations = 0L
        var intervals = 0L
        var intervalTotal = 0.0
        var lastWall = 0L
        var invalid = 0L
        var missing = 0L
        var unresponsive = 0L
        var attempts = 0L
        var responses = 0L
        var ipcTotal = 0.0
        fun summary() = Summary(name, unit, observations, intervals, intervalTotal,
            lastWall, invalid, missing, unresponsive, attempts, responses, ipcTotal)
    }
    private val rows = HashMap<String, Counter>()

    fun describe(pid: String, name: String?, unit: String?) {
        val row = rows.getOrPut(pid) { Counter() }
        if (name != null) row.name = name
        if (unit != null) row.unit = unit
    }

    fun observed(pid: String, wallMs: Long, intervalMs: Long?) {
        val row = rows.getOrPut(pid) { Counter() }
        row.observations++
        row.lastWall = maxOf(row.lastWall, wallMs)
        if (intervalMs != null && intervalMs > 0) {
            row.intervals++
            row.intervalTotal += intervalMs.toDouble()
        }
    }

    /** One aggregate per actual value IPC; for a batch this is shared call latency, not per-PID ECU latency. */
    fun transport(pid: String, responded: Boolean, ms: Double) {
        if (!ms.isFinite() || ms < 0.0) return
        val row = rows.getOrPut(pid) { Counter() }
        row.attempts++
        if (responded) row.responses++
        row.ipcTotal += ms
    }

    /** A sustained failure is one incident, not hundreds of failed-poll counts. */
    fun fault(pid: String, outcome: PidDataStore.Outcome) {
        val row = rows.getOrPut(pid) { Counter() }
        when (outcome) {
            PidDataStore.Outcome.INVALID -> row.invalid++
            PidDataStore.Outcome.MISSING -> row.missing++
            PidDataStore.Outcome.UNRESPONSIVE -> row.unresponsive++
            PidDataStore.Outcome.VALID -> Unit
        }
    }

    /** Read only the current cadence cohort; never walk the persisted catalog. */
    fun pollingCounters(ids: Set<String>): Map<String, PollingEffectivenessMonitor.Counters> =
        ids.mapNotNull { id -> rows[id]?.let {
            id to PollingEffectivenessMonitor.Counters(it.intervals, it.intervalTotal, it.attempts, it.responses)
        } }.toMap()

    fun snapshot(): Map<String, Summary> =
        Collections.unmodifiableMap(rows.mapValues { it.value.summary() })

    companion object {
        fun merge(baseline: Map<String, Summary>, delta: Map<String, Summary>): Map<String, Summary> {
            val result = LinkedHashMap(baseline)
            delta.forEach { (pid, row) -> result[pid] = (result[pid] ?: Summary()).plus(row) }
            return Collections.unmodifiableMap(result)
        }
    }
}

/** Small versioned binary summary; no Android dependency or raw sample storage. */
internal object PidCatalogCodec {
    private const val VERSION = 2
    private const val MAX_ROWS = 10_000
    fun encode(rows: Map<String, PidDataCatalog.Summary>): ByteArray {
        require(rows.size <= MAX_ROWS)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeInt(rows.size)
            rows.forEach { (id, s) ->
                out.writeUTF(id)
                out.writeBoolean(s.name != null)
                s.name?.let(out::writeUTF)
                out.writeBoolean(s.unit != null)
                s.unit?.let(out::writeUTF)
                out.writeLong(s.sourceObservations)
                out.writeLong(s.intervalCount)
                out.writeDouble(s.intervalTotalMs)
                out.writeLong(s.lastObservedWallMs)
                out.writeLong(s.invalidIncidents)
                out.writeLong(s.missingIncidents)
                out.writeLong(s.unresponsiveIncidents)
                out.writeLong(s.transportAttempts)
                out.writeLong(s.transportResponses)
                out.writeDouble(s.valueIpcTotalMs)
            }
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): Map<String, PidDataCatalog.Summary> =
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            require(version in 1..VERSION)
            val count = input.readInt()
            require(count in 0..MAX_ROWS)
            val rows = LinkedHashMap<String, PidDataCatalog.Summary>()
            repeat(count) {
                val id = input.readUTF()
                require(id.isNotBlank() && id !in rows)
                val name = if (input.readBoolean()) input.readUTF() else null
                val unit = if (input.readBoolean()) input.readUTF() else null
                val base = PidDataCatalog.Summary(name, unit, input.readLong(), input.readLong(),
                    input.readDouble(), input.readLong(), input.readLong(), input.readLong(), input.readLong())
                val s = if (version >= 2) base.copy(transportAttempts = input.readLong(),
                    transportResponses = input.readLong(), valueIpcTotalMs = input.readDouble()) else base
                require(s.sourceObservations >= 0 && s.intervalCount in 0..s.sourceObservations &&
                    s.intervalTotalMs.isFinite() && s.intervalTotalMs >= 0 &&
                    (s.intervalCount > 0 || s.intervalTotalMs == 0.0) &&
                    s.lastObservedWallMs >= 0 && s.invalidIncidents >= 0 &&
                    s.missingIncidents >= 0 && s.unresponsiveIncidents >= 0 &&
                    s.transportAttempts >= 0 && s.transportResponses in 0..s.transportAttempts &&
                    s.valueIpcTotalMs.isFinite() && s.valueIpcTotalMs >= 0.0)
                rows[id] = s
            }
            require(input.read() == -1)
            Collections.unmodifiableMap(rows)
        }
}
