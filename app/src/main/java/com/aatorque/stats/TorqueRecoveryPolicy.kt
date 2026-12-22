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

    /** End the old incident on a confirmed vehicle-session boundary. The
     * service's persisted hard-reset rate limits remain independently enforced. */
    fun vehicleSessionEnded() {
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
               fault: Boolean, correlated: Boolean, busy: Boolean): Step? {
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
            if (now - healthySince >= 60_000L) { next = 0; softAttempts = 0; blocked = false }
            return null
        }
        healthySince = -1
        if (faultSince < 0) faultSince = now
        if (!correlated) correlatedSince = -1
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
        return true
    }
    @Synchronized fun idle(): Boolean = readers == 0
    @Synchronized fun end() { paused = false }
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

/** Shutdown inference already requires previously running, stationary speed and
 * recently valid low RPM. Unknown startup is not a shutdown. */
internal object RecoveryEngineEligibility {
    fun permits(engine: EngineState.State, accConfirmed: Boolean, inferredShutdown: Boolean): Boolean =
        !accConfirmed && !inferredShutdown &&
            (engine == EngineState.State.RUNNING || engine == EngineState.State.UNKNOWN)
}
