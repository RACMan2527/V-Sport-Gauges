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
        var latestProjection: PidSampleCache.Sample? = null
        var usableProjection: PidSampleCache.Sample? = null
        var triggerIntervals: ArrayDeque<Long>? = null
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private val catalog = PidDataCatalog()
    private val knownCustom = HashSet<String>()
    private val customId = Regex("(?i)(?:21|22|e1)[0-9a-f]+,-?[0-9a-f]+")
    private val regularAt = HashMap<String, Long>()
    private var generation = 0L
    @Volatile private var session: Session? = null

    fun beginSession(nowMs: Long, wallMs: Long): Session = synchronized(lock) {
        entries.clear(); regularAt.clear()
        Session(++generation, nowMs, wallMs).also { session = it }
    }

    fun endSession(expected: Session) = synchronized(lock) {
        if (session == expected) {
            session = null
            entries.clear(); regularAt.clear()
        }
    }

    fun activeSession(): Session? = session

    /**
     * The acquisition layer supplies validated, associated values and source tokens.
     * Basic transport/sentinel screening is defensive. PID-specific range and
     * value-token identity rules remain explicit and must be migrated unchanged.
     * A cached duplicate is VALID, even if its source age is increasing.
     */
    fun publish(expected: Session, pid: String, requestedAtMs: Long, observedAtMs: Long,
                observedWallMs: Long, outcome: Outcome, value: Double? = null,
                sourceToken: Long = 0L, reason: String? = null,
                requireStableValueForToken: Boolean = false): Boolean =
        publishOutcome(expected, pid, requestedAtMs, observedAtMs, observedWallMs, outcome,
            value, sourceToken, reason, requireStableValueForToken) != null

    /** Null means the observation was superseded; otherwise return the actual
     * canonical outcome (which can differ from the caller's preliminary validation).
     * This needs no second lock, snapshot or per-sample result allocation. */
    fun publishOutcome(expected: Session, pid: String, requestedAtMs: Long, observedAtMs: Long,
                       observedWallMs: Long, outcome: Outcome, value: Double? = null,
                       sourceToken: Long = 0L, reason: String? = null,
                       requireStableValueForToken: Boolean = false): Outcome? = synchronized(lock) {
        if (expected != session || pid.isBlank() || requestedAtMs < expected.startedAtMs ||
            observedAtMs < requestedAtMs) return@synchronized null
        val entry = entries.getOrPut(pid) { Entry() }
        if (requestedAtMs < entry.requestedAt ||
            requestedAtMs == entry.requestedAt && observedAtMs <= entry.observedAt ||
            observedAtMs < entry.observedAt) return@synchronized null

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
        if (result == Outcome.INVALID && sourceToken > 0L && NativeFeed.active && !NativeFeed.standby)
            SessionDeliveryHistory.process.rejectedSample(pid,sourceToken)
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
            if (!sameToken && previous != null && previousOutcome == Outcome.VALID &&
                sourceToken > previous.sourceToken && pid !in knownCustom && customId.matches(pid))
                knownCustom.add(pid)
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
        if (pid in AplPidInventory.ids) updateProjection(expected, pid, entry, sourceToken, observedAtMs, observedWallMs)
        result
    }

    /** APL/engine views live inside the same entry, atomically with raw evidence.
     * Only trigger PIDs need a bounded source interval history for trigger qualification. */
    private fun updateProjection(expected: Session, pid: String, entry: Entry,
                                 token: Long, observed: Long, wall: Long) {
        val previous = entry.usableProjection
        val usable = entry.outcome == Outcome.VALID
        val same = previous?.sourceToken == token
        val firstSeen = if (same) previous!!.firstSeenAtMs else observed
        val changed = if (same) previous!!.changedTokenObserved else previous != null && usable
        val epochAge = if (token >= EPOCH_MS && token <= wall) wall - token else null
        val age = if (same) previous!!.ageMs(observed)?.let { maxOf(it, epochAge ?: it) } ?: epochAge else epochAge
        var interval = previous?.sourceIntervalMs
        if (usable && !same && previous != null && pid in AplPidInventory.triggerIds &&
            previous.sourceToken >= EPOCH_MS && token >= EPOCH_MS) {
            val delta = token - previous.sourceToken
            if (delta in 1L..5000L) {
                val history = entry.triggerIntervals ?: ArrayDeque<Long>().also { entry.triggerIntervals = it }
                if (history.size >= 12) history.removeFirst()
                history.addLast(delta)
                if (history.size >= 3) {
                    val sorted = history.sorted()
                    interval = sorted[sorted.lastIndex * 3 / 4]
                }
            }
        }
        val quality = if (!usable) PidValidator.Quality.SUSPECT else if (same)
            PidValidator.Quality.STALE else PidValidator.Quality.VALID
        val sample = PidSampleCache.Sample(pid, if (usable) entry.usable?.value else null, token,
            observed, firstSeen, quality, expected.generation, age, changed, interval,
            PidSampleCache.triggerAgeLimit(pid, interval), if (usable) null else entry.reason)
        entry.latestProjection = sample
        if (usable) entry.usableProjection = sample
    }

    private val strictIdentity = CorePidInventory.ids + "11,0"
    private fun conflicts(previous: Reading?, pid: String, value: Double?, token: Long): Boolean =
        pid in strictIdentity && previous != null && token == previous.sourceToken &&
            value != null && previous.value != value

    fun conflictingValue(expected: Session, pid: String, value: Double, token: Long): Boolean =
        synchronized(lock) { session == expected && conflicts(entries[pid]?.usable, pid, value, token) }

    fun publishTracked(expected: Session, pid: String, value: Double?, token: Long,
                       quality: PidValidator.Quality, observed: Long, wall: Long,
                       reason: String?, requested: Long): PidSampleCache.Sample? = synchronized(lock) {
        if (session != expected || pid !in AplPidInventory.ids) return@synchronized null
        val previous = entries[pid]?.usable
        val plausible = AplReadPolicy.plausible(pid, value, token) &&
            (pid != CorePidInventory.OBD_SPEED || value != null && value in 0.0..255.0) &&
            (token < EPOCH_MS || token <= wall)
        val conflict = conflicts(previous, pid, value, token)
        val usable = quality != PidValidator.Quality.SUSPECT && plausible && !conflict
        if (usable && previous != null && token < previous.sourceToken &&
            token >= EPOCH_MS && previous.sourceToken >= EPOCH_MS) return@synchronized null
        val detail = reason ?: when {
            usable -> null
            conflict -> "conflicting_source_value"
            token <= 0L -> "missing_timestamp"
            else -> "invalid_value"
        }
        val outcome = when {
            usable -> Outcome.VALID
            detail == "missing_timestamp" || detail == "response_size" -> Outcome.MISSING
            detail?.startsWith("exception_") == true -> Outcome.UNRESPONSIVE
            else -> Outcome.INVALID
        }
        if (!publish(expected, pid, requested, observed, wall, outcome, if (usable) value else null,
                token, detail, requireStableValueForToken = pid in strictIdentity)) return@synchronized null
        entries[pid]?.latestProjection
    }

    fun projectionSnapshot(expected: Session, ids: Collection<String>, usable: Boolean = false): Map<String, PidSampleCache.Sample> =
        synchronized(lock) {
            if (session != expected) emptyMap() else buildMap {
                for (pid in ids) {
                    val e = this@PidDataStore.entries[pid] ?: continue
                    val sample = if (usable) e.usableProjection else e.latestProjection
                    if (sample != null) put(pid, sample)
                }
            }
        }

    fun coreProjection(expected: Session): PidSampleCache.CoreSnapshot = synchronized(lock) {
        PidSampleCache.CoreSnapshot(projectionSnapshot(expected, CorePidInventory.ids),
            projectionSnapshot(expected, CorePidInventory.ids, usable = true))
    }

    fun regularOwner(expected: Session, pid: String, now: Long) = synchronized(lock) {
        if (session == expected && pid in AplPidInventory.ids) regularAt[pid] = now
    }
    fun regularPolling(expected: Session, pid: String, now: Long, period: Long): Boolean = synchronized(lock) {
        session == expected && regularAt[pid]?.let { now - it in 0L..maxOf(350L, period * 3) } == true
    }

    fun learnedCustom(): Set<String> = synchronized(lock) { knownCustom.toSet() }
    fun restoreLearnedCustom(ids: Set<String>) = synchronized(lock) { knownCustom.addAll(ids.filter { customId.matches(it) }) }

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

    fun recordTransport(expected: Session?, ids: Array<String>, responded: Boolean, ms: Double) = synchronized(lock) {
        if (expected != null && expected == session)
            for (pid in ids) catalog.transport(pid, responded, ms)
    }

    /** Metadata comes only from existing Torque metadata calls, not a new query. */
    fun describe(pid: String, name: String?, unit: String?) = synchronized(lock) {
        if (pid.isNotBlank()) catalog.describe(pid, name, unit)
    }

    /** Capture existing primitive counters at a window boundary, under the
     * existing lock. Deltas are compared only inside the same ECU session. */
    fun pollingCounters(expected: Session, ids: Set<String>): Map<String, PollingEffectivenessMonitor.Counters> =
        synchronized(lock) { if (session == expected) catalog.pollingCounters(ids) else emptyMap() }

    /** Only used at a diagnostic/checkpoint boundary, never on each sample. */
    fun catalogSnapshot(): Map<String, PidDataCatalog.Summary> = synchronized(lock) { catalog.snapshot() }

    private companion object {
        const val EPOCH_MS = 1_000_000_000_000L
    }
}
