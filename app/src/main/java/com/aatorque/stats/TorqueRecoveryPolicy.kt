package com.aatorque.stats

/** Separate transport recovery from PID validity, physical engine state and fuel accounting. */
internal class TorqueRecoveryPolicy {
    enum class Step { REFRESH, REBIND, REINITIALIZE_ADAPTER, RESTART_TORQUE }
    private var faultSince = -1L
    private var healthySince = -1L
    private var correlatedSince = -1L
    private var softAttempts = 0
    private var lastAction = -1L
    private var next = 0
    private var blocked = false
    fun abandon() { blocked = true }
    fun diagnostic(now: Long): String = "next=${Step.values().getOrNull(next) ?: "EXHAUSTED"} " +
        "faultMs=${if (faultSince < 0) 0 else now-faultSince} correlatedMs=${if (correlatedSince < 0) 0 else now-correlatedSince} " +
        "softAttempts=$softAttempts blocked=$blocked adapterAttempted=$adapterReset restartAttempted=$restarted " +
        "sinceActionMs=${if (lastAction < 0) -1 else now-lastAction}"
    private var restarted = false
    private var adapterReset = false
    private var unpoweredSince = -1L
    // Track continuous failure of the same PID, rather than inheriting a timer
    // from a transient bootstrap/previous dashboard fault.
    private val missingSince = mutableMapOf<String, Long>()
    private var incidentTargets = emptySet<String>()

    data class TargetedAction(val step: Step, val targets: Set<String>)

    fun updateTargets(now: Long, powered: Boolean, eligible: Boolean, connected: Boolean,
                      coreMissing: Set<String>, customStalled: Set<String>, activeGaugeMissing: Set<String>,
                      busy: Boolean): TargetedAction? {
        if (!powered || !eligible || !connected || busy) {
            // An exclusive recovery intentionally pauses readers. Preserve the
            // incident ladder, but never count that pause as PID failure time.
            missingSince.clear()
            update(now, powered, eligible, connected, false, false, busy)
            return null
        }
        val core = coreMissing
        val custom = customStalled.filterNotTo(linkedSetOf()) { isDerivedTorquePid(it) }
        val faults = core + custom + activeGaugeMissing.filterNot { isDerivedTorquePid(it) }
        missingSince.keys.retainAll(faults)
        for (pid in faults) missingSince.putIfAbsent(pid, now)
        val faultStart = missingSince.values.minOrNull()
        // Two continuously missing core PIDs OR two continuously stalled
        // learned custom PIDs. Unrelated/rotating faults cannot be combined.
        fun pairStart(ids: Set<String>): Long? =
            ids.mapNotNull { missingSince[it] }.sorted().getOrNull(1)
        val correlationStart = listOfNotNull(pairStart(core), pairStart(custom)).minOrNull()
        val sustained = faults.filterTo(linkedSetOf()) { now - (missingSince[it] ?: now) >= 30_000L }
        // A momentary core warm-up during rebind must not reset a custom-PID
        // incident. Only an independently sustained, unrelated fault may do so.
        if (sustained.isNotEmpty() && incidentTargets.isNotEmpty() && faults.intersect(incidentTargets).isEmpty()) {
            next = 0
            softAttempts = 0
            blocked = false
            incidentTargets = emptySet()
        }
        val step = update(now, powered, eligible, connected, faults.isNotEmpty(),
            correlationStart != null, busy, faultStart, correlationStart) ?: return null
        incidentTargets = sustained
        if (step != Step.REFRESH) missingSince.clear()
        return TargetedAction(step, sustained)
    }

    companion object {
        // Torque's ff-prefixed calculations (trip time/distance/MPG, etc.)
        // are not ECU transport evidence. Their consumers retain local retry
        // and diagnostics; they cannot trigger a global recovery/link icon.
        internal fun isDerivedTorquePid(pid: String): Boolean = pid.startsWith("ff", ignoreCase = true)
    }

    /** End the old incident on a confirmed vehicle-session boundary. The
     * service's persisted hard-reset rate limits remain independently enforced. */
    fun vehicleSessionEnded() {
        missingSince.clear(); incidentTargets = emptySet()
        faultSince = -1; healthySince = -1; correlatedSince = -1; lastAction = -1
        next = 0; softAttempts = 0; blocked = false
        restarted = false; adapterReset = false; unpoweredSince = -1
    }

    /** Only called after our own rebind/reinit failed to restore contact, not
     * on an ordinary vehicle disconnect. There is no adapter lock to request
     * if it is no longer connected, so the remaining safe step is graceful quit. */
    fun linkLostFallback(now: Long, eligible: Boolean, busy: Boolean): Step? {
        if (!eligible || busy || blocked || restarted || next !in 2..3 ||
            lastAction < 0 || now - lastAction < 45_000L) return null
        next = Step.values().size
        lastAction = now
        restarted = true
        return Step.RESTART_TORQUE
    }

    /** One ladder per incident, one adapter/quit attempt per powered interval.
     * No escalation on a single unsupported sensor, a momentary cache, or a known OFF/ACC. */
    fun update(now: Long, powered: Boolean, eligible: Boolean, connected: Boolean,
               fault: Boolean, correlated: Boolean, busy: Boolean,
               targetFaultSince: Long? = null, targetCorrelatedSince: Long? = null): Step? {
        if (!powered) {
            if (unpoweredSince < 0) unpoweredSince = now
            if (!busy && now - unpoweredSince >= 30_000L) {
                val since = unpoweredSince
                vehicleSessionEnded()
                unpoweredSince = since
            }
            return null
        }
        unpoweredSince = -1
        if (busy || !connected || !eligible) {
            healthySince = -1
            // An ineligible moment must not count toward the sustained-fault threshold.
            faultSince = -1
            correlatedSince = -1
            return null
        }
        if (!fault) {
            faultSince = -1
            correlatedSince = -1
            if (healthySince < 0) healthySince = now
            if (now - healthySince >= 60_000L) { next = 0; softAttempts = 0; blocked = false; incidentTargets = emptySet() }
            return null
        }
        healthySince = -1
        if (targetFaultSince != null) faultSince = targetFaultSince
        else if (faultSince < 0) faultSince = now
        if (!correlated) correlatedSince = -1
        else if (targetCorrelatedSince != null) correlatedSince = targetCorrelatedSince
        else if (correlatedSince < 0) correlatedSince = now
        if (now - faultSince < 30_000L || (lastAction >= 0 && now - lastAction < 45_000L)) return null
        if (blocked || next >= Step.values().size) return null
        if (next > 0 && (correlatedSince < 0 || now - correlatedSince < 30_000L)) {
            // Retain bounded soft recovery for isolated PID trouble; never reset the
            // entire transport on that evidence alone.
            if (!correlated && next == 1 && softAttempts < 3 && now - lastAction >= 120_000L) {
                lastAction = now
                softAttempts++
                return Step.REFRESH
            }
            return null
        }
        val step = Step.values()[next++]
        lastAction = now
        if (step == Step.REFRESH) softAttempts++
        if (step == Step.REINITIALIZE_ADAPTER) {
            if (adapterReset) return null
            adapterReset = true
        }
        if (step == Step.RESTART_TORQUE) {
            if (restarted) return null
            restarted = true
        }
        return step
    }
}

/** Nonblocking reader admission. Recovery only touches the adapter after all
 * admitted IPC consumers have returned. No work waits on the UI/polling threads. */
internal object TorqueRecoveryGate {
    @Volatile var paused = false
        private set
    @Volatile var generation = 0L
        private set
    @Volatile var resumedAtMs = Long.MIN_VALUE
        private set
    private var readers = 0
    private val depth = ThreadLocal.withInitial { 0 }

    @Synchronized fun enter(): Boolean {
        val n = depth.get() ?: 0
        if (paused && n == 0) return false
        depth.set(n + 1)
        readers++
        return true
    }
    @Synchronized fun leave() {
        val n = depth.get() ?: 0
        check(n > 0 && readers > 0)
        if (n == 1) depth.remove() else depth.set(n - 1)
        readers--
    }
    @Synchronized fun begin(): Boolean {
        if (paused) return false
        paused = true
        generation++
        return true
    }
    @Synchronized fun idle(): Boolean = readers == 0
    @Synchronized fun end(nowMs: Long = Long.MIN_VALUE) {
        if (paused) resumedAtMs = nowMs
        paused = false
    }
}

/** Torque owns the adapter; only a lock returned as acquired may be released.
 * A rejected or ambiguous lock must never be taken away from another plugin. */
internal object TorqueAdapterReset {
    data class Result(val lock: Int, val released: Boolean?, val reinitialize: Boolean) {
        val safeToContinue: Boolean get() = lock != -2 && lock != -6 && (lock != 0 || released == true)
    }

    fun perform(request: () -> Int, release: (Boolean) -> Boolean,
                stillEligible: () -> Boolean): Result {
        val lock = request()
        if (lock != 0) return Result(lock, null, false)
        var reinitialize = false
        var released = false
        try {
            reinitialize = stillEligible()
        } finally {
            released = release(reinitialize)
        }
        return Result(lock, released, reinitialize)
    }
}

/** Admission is distinct from engine classification: the runtime PID can advance
 * during remote start while all standard core PIDs still have old source tokens.
 * Latch only proven normal telemetry or independently corroborated movement.
 * Main-thread writer; recovery worker reads the volatile qualification. */
internal class RecoverySessionQualification {
    enum class Source { NONE, STANDARD_CORE, GPS_MOVEMENT }
    @Volatile var source = Source.NONE
        private set
    val qualified: Boolean get() = source != Source.NONE
    private var firstMotionFix = -1L

    fun reset() {
        source = Source.NONE
        firstMotionFix = -1L
    }

    fun disconnected(preserveForOwnRecovery: Boolean) {
        firstMotionFix = -1L
        if (!preserveForOwnRecovery) reset()
    }

    fun observe(now: Long, powered: Boolean, engine: EngineState.State,
                stopped: Boolean, coreReady: Boolean, freshRpm: Boolean,
                motionFix: Long?): Source {
        if (!powered || stopped || engine == EngineState.State.OFF ||
            engine == EngineState.State.DISCONNECTED) {
            reset()
            return source
        }
        if (qualified) return source
        if (engine == EngineState.State.RUNNING && coreReady && freshRpm) {
            source = Source.STANDARD_CORE
            firstMotionFix = -1L
            return source
        }
        // A timeout alone cannot distinguish a stationary remote start from an
        // initial Torque failure. Two independent precise moving GPS fixes can.
        val fix = motionFix?.takeIf { now - it in 0L..2500L }
        if (fix == null) firstMotionFix = -1L
        else if (firstMotionFix < 0L || fix < firstMotionFix || fix - firstMotionFix > 5000L)
            firstMotionFix = fix
        else if (fix - firstMotionFix >= 500L) {
            source = Source.GPS_MOVEMENT
            firstMotionFix = -1L
        }
        return source
    }
}

internal object RecoveryEngineEligibility {
    fun permits(engine: EngineState.State, accConfirmed: Boolean, inferredShutdown: Boolean,
                qualified: Boolean): Boolean =
        qualified && !accConfirmed && !inferredShutdown &&
            (engine == EngineState.State.RUNNING || engine == EngineState.State.UNKNOWN)
}
