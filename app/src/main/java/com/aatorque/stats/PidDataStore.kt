package com.aatorque.stats

/** Canonical session store owned by PidDataManager, not a polling worker.
 * One short lock protects publication, lifecycle boundaries and coherent batch reads.
 * No IPC, disk access, sorting or per-consumer notifications on the write path. */
internal class PidDataStore {
    data class Session internal constructor(val generation: Long, val startedAtMs: Long, val startedWallMs: Long)

    /** Result of an attempted observation, not a cadence/health score. */
    enum class Outcome { VALID, INVALID, MISSING, UNRESPONSIVE }

    data class Reading internal constructor(
        val value: Double,
        val sourceToken: Long,
        val firstObservedAtMs: Long,
        val ageAtFirstObservationMs: Long?,
        val currentSessionEvidence: Boolean
    ) {
        /** Unknown for opaque source tokens; never substitutes poll completion time. */
        fun sourceAgeMs(nowMs: Long): Long? = ageAtFirstObservationMs?.let {
            it + (nowMs - firstObservedAtMs).coerceAtLeast(0L)
        }
        fun tokenHeldForMs(nowMs: Long): Long = (nowMs - firstObservedAtMs).coerceAtLeast(0L)
    }

    data class State internal constructor(
        val session: Session,
        val outcome: Outcome,
        val lastAttemptAtMs: Long,
        val lastObservedAtMs: Long,
        val lastResponseAtMs: Long?,
        val lastUsable: Reading?,
        val reason: String?
    ) {
        val currentReading: Reading? get() =
            lastUsable?.takeIf { outcome == Outcome.VALID && it.currentSessionEvidence }
    }

    private class Entry {
        var requestedAt = Long.MIN_VALUE
        var observedAt = Long.MIN_VALUE
        var lastResponse: Long? = null
        var outcome: Outcome? = null
        var usable: Reading? = null
        var reason: String? = null
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private val catalog = PidDataCatalog()
    private var generation = 0L
    private var session: Session? = null

    fun beginSession(nowMs: Long, wallMs: Long): Session = synchronized(lock) {
        entries.clear()
        Session(++generation, nowMs, wallMs).also { session = it }
    }

    fun endSession(expected: Session) = synchronized(lock) {
        if (session == expected) {
            session = null
            entries.clear()
        }
    }

    fun activeSession(): Session? = synchronized(lock) { session }

    /**
     * The acquisition layer supplies validated, associated values and source tokens.
     * Basic transport/sentinel screening is defensive. PID-specific range and
     * value-token identity rules remain explicit and must be migrated unchanged.
     * A cached duplicate is VALID, even if its source age is increasing.
     */
    fun publish(expected: Session, pid: String, requestedAtMs: Long, observedAtMs: Long,
                observedWallMs: Long, outcome: Outcome, value: Double? = null,
                sourceToken: Long = 0L, reason: String? = null,
                requireStableValueForToken: Boolean = false): Boolean = synchronized(lock) {
        if (expected != session || pid.isBlank() || requestedAtMs < expected.startedAtMs ||
            observedAtMs < requestedAtMs) return@synchronized false
        val entry = entries.getOrPut(pid) { Entry() }
        if (requestedAtMs < entry.requestedAt ||
            requestedAtMs == entry.requestedAt && observedAtMs <= entry.observedAt ||
            observedAtMs < entry.observedAt) return@synchronized false

        val previous = entry.usable
        val previousOutcome = entry.outcome
        var result = outcome
        var detail = reason
        if (result == Outcome.VALID) {
            val invalid = when {
                value == null || !value.isFinite() || kotlin.math.abs(value) >= Float.MAX_VALUE.toDouble() -> "invalid_value"
                sourceToken <= 0L -> "missing_source_timestamp"
                sourceToken >= EPOCH_MS && sourceToken > observedWallMs -> "future_source_timestamp"
                previous != null && previous.sourceToken >= EPOCH_MS && sourceToken >= EPOCH_MS &&
                    sourceToken < previous.sourceToken -> "source_timestamp_regressed"
                requireStableValueForToken && previous != null && previous.sourceToken == sourceToken &&
                    previous.value != value -> "conflicting_source_value"
                else -> null
            }
            if (invalid != null) {
                result = Outcome.INVALID
                detail = invalid
            }
        }

        entry.requestedAt = requestedAtMs
        entry.observedAt = observedAtMs
        if (result != Outcome.UNRESPONSIVE) entry.lastResponse = observedAtMs
        entry.outcome = result
        entry.reason = if (result == Outcome.VALID) null else detail

        if (result == Outcome.VALID) {
            val accepted = requireNotNull(value)
            val sameToken = previous?.sourceToken == sourceToken
            val evidence = if (sourceToken >= EPOCH_MS) sourceToken >= expected.startedWallMs
                else previous != null && previous.sourceToken < EPOCH_MS &&
                    (!sameToken || previous.currentSessionEvidence)
            val reading = if (sameToken && previous != null) {
                // Retain the original timestamp age; no allocation for an unchanged cached value.
                if (previous.value == accepted) previous else previous.copy(value = accepted)
            } else {
                Reading(accepted, sourceToken, observedAtMs,
                    if (sourceToken >= EPOCH_MS) observedWallMs - sourceToken else null, evidence)
            }
            entry.usable = reading
            if (!sameToken && reading.currentSessionEvidence) {
                val interval = if (previousOutcome == Outcome.VALID && previous != null &&
                    previous.currentSessionEvidence && previous.sourceToken >= EPOCH_MS &&
                    sourceToken >= EPOCH_MS && sourceToken > previous.sourceToken)
                    sourceToken - previous.sourceToken else null
                catalog.observed(pid, observedWallMs, interval)
            }
        } else if (previousOutcome != result) {
            catalog.fault(pid, result)
        }
        true
    }

    /** Returns the shared immutable object; no snapshot allocation for ordinary display reads. */
    fun currentReading(expected: Session, pid: String): Reading? = synchronized(lock) {
        if (session != expected) null else {
            val entry = entries[pid]
            if (entry?.outcome == Outcome.VALID) entry.usable?.takeIf { it.currentSessionEvidence } else null
        }
    }

    /** Diagnostic and specialized consumers may explicitly inspect last usable data and outcome. */
    fun state(expected: Session, pid: String): State? = synchronized(lock) {
        if (session != expected) null else entries[pid]?.let { stateOf(expected, it) }
    }

    /** One coherent view for recording, engine evidence or recovery verification. */
    fun snapshot(expected: Session, ids: Collection<String>): Map<String, State> = synchronized(lock) {
        if (session != expected) emptyMap() else {
            val result = LinkedHashMap<String, State>()
            for (pid in ids) entries[pid]?.let { entry -> result[pid] = stateOf(expected, entry) }
            java.util.Collections.unmodifiableMap(result)
        }
    }

    private fun stateOf(expected: Session, entry: Entry): State =
        State(expected, requireNotNull(entry.outcome), entry.requestedAt, entry.observedAt,
            entry.lastResponse, entry.usable, entry.reason)

    /** Metadata comes only from existing Torque metadata calls, not a new query. */
    fun describe(pid: String, name: String?, unit: String?) = synchronized(lock) {
        if (pid.isNotBlank()) catalog.describe(pid, name, unit)
    }

    /** Only used at a diagnostic/checkpoint boundary, never on each sample. */
    fun catalogSnapshot(): Map<String, PidDataCatalog.Summary> = synchronized(lock) { catalog.snapshot() }

    private companion object {
        const val EPOCH_MS = 1_000_000_000_000L
    }
}
