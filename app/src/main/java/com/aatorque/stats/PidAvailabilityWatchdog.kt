package com.aatorque.stats

/** One state machine per service; inputs are canonical manager evidence. */
class PidAvailabilityWatchdog {
    private var connectedAt = -1L
    private var unhealthyAt = -1L
    private var lastAttempt = -1L
    private var attempts = 0
    private var degraded = false
    private var announced = false
    private var lastMissing = emptySet<String>()
    private var inventory = emptySet<String>()

    fun reset() {
        connectedAt = -1L; unhealthyAt = -1L; lastAttempt = -1L
        attempts = 0; degraded = false; announced = false; lastMissing = emptySet(); inventory = emptySet()
    }

    fun update(now: Long, connected: Boolean, off: Boolean,
               required: Set<String>, recover: (Int, Set<String>) -> Unit,
               observedMissing: Set<String>? = null, recoveryAllowed: Boolean = true, retryEnabled: Boolean = true) {
        if (!connected) { if (connectedAt >= 0L) reset(); return }
        if (inventory != required) {
            reset()
            inventory = required
        }
        if (connectedAt < 0L) {
            connectedAt = now
            DiagnosticLog.event("BACKGROUND_OP_START", "op=pid_watchdog stage=monitoring required=${required.size}")
        }
        if (off) { announced = false; unhealthyAt = -1L; degraded = false; attempts = 0; lastAttempt = -1L; return }
        val missing = observedMissing ?: PidDataManager.process.evidence(required, now, System.currentTimeMillis(), EngineState.connectionStartedAt()).missing(required)
        if (missing.isEmpty()) {
            if (degraded) DiagnosticLog.event("PID_AVAILABILITY_RECOVERED",
                "durationMs=${now - unhealthyAt} attempts=$attempts")
            if (!announced) DiagnosticLog.event("BACKGROUND_OP_START", "op=pid_watchdog stage=first_healthy required=${required.size}")
            announced = true; degraded = false; unhealthyAt = -1L; attempts = 0
            lastMissing = emptySet()
            return
        }
        if (unhealthyAt < 0L) unhealthyAt = now
        if (now - connectedAt < 30_000L || now - unhealthyAt < 30_000L) return
        if (!degraded) {
            degraded = true
            DiagnosticLog.event("PID_AVAILABILITY_DEGRADED", "missing=${missing.joinToString(";")} durationMs=${now - unhealthyAt}")
        } else if (lastMissing != missing) {
            DiagnosticLog.event("PID_AVAILABILITY_CHANGED", "missing=${missing.joinToString(";")}")
        }
        lastMissing = missing
        if (recoveryAllowed && retryEnabled && attempts < 3 && (lastAttempt < 0L || now - lastAttempt >= 120_000L)) {
            lastAttempt = now
            attempts++
            recover(attempts, missing)
        }
    }
}
