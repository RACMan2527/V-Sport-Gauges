package com.aatorque.stats

/** One coherent read of manager-owned evidence, shared by diagnostics and recovery.
 * A valid repeated response is healthy; only context-specific cessation is a fault. */
internal class PidHealthEvidence(
    val states: Map<String, PidDataStore.State>,
    val learned: Set<String>,
    val now: Long,
    val wall: Long,
    val connectionEpoch: Long
) {
    enum class Status { WAITING, RESPONDING, INVALID, MISSING, UNRESPONSIVE, SOURCE_STOPPED }

    private fun limit(pid: String) = if (pid.startsWith("ff", true) || pid == "2f,0") 15_000L else 5_000L
    fun status(pid: String): Status {
        val s = states[pid] ?: return Status.WAITING
        if (now - s.lastObservedAtMs > limit(pid)) return Status.UNRESPONSIVE
        return when (s.outcome) {
            PidDataStore.Outcome.VALID -> Status.RESPONDING
            PidDataStore.Outcome.INVALID -> Status.INVALID
            PidDataStore.Outcome.MISSING -> Status.MISSING
            PidDataStore.Outcome.UNRESPONSIVE -> Status.UNRESPONSIVE
        }
    }
    fun missing(ids: Set<String>): Set<String> = ids.filterTo(linkedSetOf()) { status(it) != Status.RESPONDING }

    fun readinessMissing(): Set<String> = CorePidInventory.ids.filterTo(linkedSetOf()) { pid ->
        val reading = states[pid]?.currentReading
        reading == null || status(pid) != Status.RESPONDING ||
            !AplReadPolicy.plausible(pid, reading.value, reading.sourceToken) ||
            !BackgroundCoreReadiness.current(reading.sourceToken, connectionEpoch, wall)
    }

    private fun moving(): Boolean {
        val speed = states[CorePidInventory.OBD_SPEED]?.currentReading ?: return false
        return speed.value > 0.0 &&
            BackgroundCoreReadiness.current(speed.sourceToken, connectionEpoch, wall)
    }

    /** Startup still needs all four current core signals. During operation,
     * stationary speed/pedal/load caches cannot themselves cause a link reset.
     * Corroborated RPM/source cessation (or a missing/invalid response) can. */
    fun coreFaults(): Set<String> {
        val unavailable = missing(CorePidInventory.ids).toMutableSet()
        val notCurrent = readinessMissing()
        if (CorePidInventory.RPM in notCurrent && (notCurrent.size >= 2 || moving()))
            unavailable.addAll(notCurrent)
        return unavailable
    }

    /** Only historically advancing custom sensors, and only with motion
     * evidence, qualify for a held-source freeze. Actual failures remain faults
     * even while stopped; callers apply engine/power eligibility. */
    fun stalledCustom(ids: Set<String>): Set<String> = ids.intersect(learned).filterTo(linkedSetOf()) { pid ->
        val s = states[pid]
        if (status(pid) != Status.RESPONDING || s?.lastUsable == null) true
        else moving() && (s.lastUsable.tokenHeldForMs(now) > 30_000L ||
            (s.lastUsable.sourceAgeMs(now) ?: 0L) > 30_000L)
    }

    fun baseline(ids: Set<String>): Map<String, Long?> = ids.associateWith { states[it]?.lastUsable?.sourceToken }

    fun pending(baseline: Map<String, Long?>, started: Long): Set<String> =
        baseline.keys.filterTo(linkedSetOf()) { pid ->
            val s = states[pid] ?: return@filterTo true
            val r = s.lastUsable ?: return@filterTo true
            if (status(pid) != Status.RESPONDING || s.lastAttemptAtMs < started ||
                s.lastObservedAtMs < started) return@filterTo true
            val core = pid in CorePidInventory.ids
            if (!core && pid !in learned) return@filterTo false
            val token = r.sourceToken
            val previous = baseline[pid]
            val epoch = token >= 1_000_000_000_000L
            val current = if (core) BackgroundCoreReadiness.current(token, connectionEpoch, wall)
                else if (epoch) token >= connectionEpoch && wall - token in 0L..30_000L
                else r.currentSessionEvidence
            val advanced = if (previous != null && previous > 0L) token > previous
                else if (epoch) token >= wall - (now - started).coerceAtLeast(0L)
                else r.currentSessionEvidence && r.firstObservedAtMs >= started
            !current || !advanced
        }

    fun describe(ids: Set<String>): String = ids.sorted().joinToString(";") { pid ->
        val s = states[pid]
        val r = s?.lastUsable
        "$pid:status=${status(pid)},token=${r?.sourceToken},observedAgeMs=${s?.let { (now - it.lastObservedAtMs).coerceAtLeast(0L) }},sourceAgeMs=${r?.sourceAgeMs(now)},heldMs=${r?.tokenHeldForMs(now)},reason=${s?.reason}"
    }
}

internal enum class PidHealthMode { HIDDEN, BLUE, YELLOW, RED }

/** Only the existing one-second lifecycle pass evaluates alerts; there is no
 * per-poll score, calibration window, or separate collection of PID samples. */
internal class PidHealthMonitor {
    data class Row(val id: String, val status: PidHealthEvidence.Status, val sourceToken: Long?,
        val responseAgeMs: Long?, val sourceAgeMs: Long?, val heldMs: Long?, val reason: String?,
        val owners: List<String>, val alertTracked: Boolean, val faultForMs: Long)
    data class Snapshot(val rows: List<Row> = emptyList(), val mode: PidHealthMode = PidHealthMode.HIDDEN,
        val changedAt: Long = 0L, val recovered: Boolean = false, val running: Boolean = false) {
        val active: Int get() = rows.size
        fun count(status: PidHealthEvidence.Status): Int = rows.count { it.status == status }
        val responding: Int get() = count(PidHealthEvidence.Status.RESPONDING)
        val faults: Int get() = rows.count { it.status != PidHealthEvidence.Status.RESPONDING && it.status != PidHealthEvidence.Status.WAITING }
    }
    private val expectedSince = HashMap<String, Long>()
    private val faultSince = HashMap<String, Long>()
    private var session: Long? = null
    @Volatile private var snapshot = Snapshot()
    fun latest(): Snapshot = snapshot
    @Synchronized fun reset() {
        session = null; expectedSince.clear(); faultSince.clear(); snapshot = Snapshot()
    }

    @Synchronized fun update(generation: Long?, evidence: PidHealthEvidence,
                             owners: Map<String, List<String>>, gaugeIds: Set<String>,
                             running: Boolean): Snapshot {
        if (session != generation) { reset(); session = generation }
        if (generation == null) return snapshot
        val ids = owners.keys
        expectedSince.keys.retainAll(ids)
        faultSince.keys.retainAll(ids)
        if (!running) faultSince.clear()
        val core = if (running) evidence.coreFaults() else emptySet()
        val custom = if (running) evidence.stalledCustom(ids) else emptySet()
        val rows = ids.map { pid ->
            val expected = expectedSince.getOrPut(pid) { evidence.now }
            val raw = evidence.status(pid)
            val state = evidence.states[pid]
            val effective = if (raw == PidHealthEvidence.Status.RESPONDING && (pid in core || pid in custom))
                PidHealthEvidence.Status.SOURCE_STOPPED else raw
            val tracked = running && (pid in CorePidInventory.ids ||
                pid in gaugeIds && !TorqueRecoveryPolicy.isDerivedTorquePid(pid))
            val fault = tracked && effective != PidHealthEvidence.Status.RESPONDING &&
                (effective != PidHealthEvidence.Status.WAITING || evidence.now - expected >= 5_000L)
            val forMs = if (fault) evidence.now - faultSince.getOrPut(pid) { evidence.now }
                else { faultSince.remove(pid); 0L }
            Row(pid, effective, state?.lastUsable?.sourceToken,
                state?.lastResponseAtMs?.let { (evidence.now - it).coerceAtLeast(0L) }, state?.lastUsable?.sourceAgeMs(evidence.now),
                state?.lastUsable?.tokenHeldForMs(evidence.now), state?.reason, owners[pid].orEmpty(), tracked, forMs)
        }
        val mode = when {
            rows.any { it.faultForMs >= 5_000L } -> PidHealthMode.RED
            rows.any { it.faultForMs >= 2_000L } -> PidHealthMode.YELLOW
            else -> PidHealthMode.HIDDEN
        }
        val previous = snapshot
        val healthy = running && rows.any { it.alertTracked } &&
            rows.none { it.alertTracked && it.status != PidHealthEvidence.Status.RESPONDING }
        val changed = if (previous.mode != mode) evidence.now else previous.changedAt
        val recovered = healthy && mode == PidHealthMode.HIDDEN &&
            (previous.mode != PidHealthMode.HIDDEN || previous.recovered)
        return Snapshot(rows, mode, changed, recovered, running).also { snapshot = it }
    }
}
