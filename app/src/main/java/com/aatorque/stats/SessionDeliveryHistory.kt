package com.aatorque.stats

/** Diagnostic history only: a reconnect, temporary loss of demand, or clearing
 * the live warning does not erase prior incidents. No influence on validation,
 * active health, recovery admission or gauge/fuel consumers. */
internal class SessionDeliveryHistory(private val event: (String) -> Unit = {}) {
    data class Snapshot(val faults: Long = 0L, val recovered: Long = 0L,
        val recoveryAttempts: Long = 0L, val open: Int = 0,
        val invalid: Long = 0L, val missing: Long = 0L)
    private data class Fault(val began: Long, val cause: String)
    private val active = mutableMapOf<String,Fault>()
    private var faults = 0L
    private var recovered = 0L
    private var attempts = 0L
    private var invalid = 0L
    private var missing = 0L
    private val rejected = mutableMapOf<String,Long>()

    // Physical attempts are recorded once by the adapter. Tokenless cache
    // placeholders must never produce another failed acquisition.
    @Synchronized fun acquisition(invalidReplies: Int, missingReplies: Int) {
        invalid += invalidReplies
        missing += missingReplies
    }

    @Synchronized fun rejectedSample(pid: String, token: Long) {
        if (token <= 0L || rejected[pid] == token) return
        rejected[pid] = token
        invalid++
    }

    @Synchronized fun observe(now: Long, health: PidHealthMonitor.Snapshot) {
        if (!health.running) return
        for (row in health.rows) {
            if (!row.alertTracked) continue
            val old = active[row.id]
            if (row.status == PidHealthEvidence.Status.RESPONDING) {
                if (old != null) {
                    active.remove(row.id)
                    recovered++
                    event("state=recovered pid=${row.id} durationMs=${now-old.began} cause=${old.cause}")
                }
            } else if (row.faultForMs >= 2000L) {
                val cause = "${row.status}:${row.reason ?: "unspecified"}"
                if (old == null) {
                    val began = now-row.faultForMs
                    active[row.id] = Fault(began,cause)
                    faults++
                    event("state=fault pid=${row.id} cause=$cause began=$began")
                } else if (old.cause != cause) {
                    active[row.id] = old.copy(cause=cause)
                    event("state=cause_changed pid=${row.id} cause=$cause durationMs=${now-old.began}")
                }
            }
        }
    }

    @Synchronized fun recoveryAttempt(source: String, reason: String) {
        attempts++
        event("state=recovery_attempt source=$source reason=$reason count=$attempts")
    }

    @Synchronized fun snapshot() = Snapshot(faults,recovered,attempts,active.size,invalid,missing)

    @Synchronized fun reset(reason: String) {
        event("state=reset reason=$reason faults=$faults recovered=$recovered recoveryAttempts=$attempts open=${active.size} invalid=$invalid missing=$missing")
        rejected.clear(); invalid=0L; missing=0L
        active.clear(); faults=0L; recovered=0L; attempts=0L
    }

    companion object {
        val process by lazy { SessionDeliveryHistory { DiagnosticLog.event("PID_SESSION_HISTORY",it) } }
    }
}
