package com.aatorque.stats

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/** Passive observations from the existing gauge and fuel consumers. */
object PidAvailability {
    private data class Seen(val token: Long, val changedAt: Long, val valid: Boolean, val observedAt: Long)
    private val samples = ConcurrentHashMap<String, Seen>()
    fun observe(pid: String, token: Long, valid: Boolean, now: Long = SystemClock.elapsedRealtime()) {
        samples.compute(pid) { _, old ->
            Seen(token, if (old != null && old.token == token) old.changedAt else now,
                valid && token > 0L, now)
        }
    }
    fun clear() = samples.clear()
    fun missing(required: Set<String>, now: Long, wall: Long): Set<String> =
        required.filterTo(linkedSetOf()) { pid ->
            val s = samples[pid] ?: return@filterTo true
            val limit = if (pid.startsWith("ff")) 15_000L else if (pid == "2f,0") 15_000L else 5_000L
            !s.valid || now - s.observedAt > limit || now - s.changedAt > limit ||
                (s.token >= 1_000_000_000_000L && (s.token > wall || wall - s.token > limit))
        }
}

/** One state machine per service; retries never reset trip accounting or Torque. */
class PidAvailabilityWatchdog {
    private var connectedAt = -1L
    private var unhealthyAt = -1L
    private var lastAttempt = -1L
    private var attempts = 0
    private var degraded = false
    private var announced = false
    private var lastMissing = emptySet<String>()

    fun reset() {
        connectedAt = -1L; unhealthyAt = -1L; lastAttempt = -1L
        attempts = 0; degraded = false; announced = false; lastMissing = emptySet()
        PidAvailability.clear()
    }

    fun update(now: Long, connected: Boolean, running: Boolean, off: Boolean,
               required: Set<String>, sound: (Boolean) -> Unit, recover: (Int, Set<String>) -> Unit) {
        if (!connected) { if (connectedAt >= 0L) reset(); return }
        if (connectedAt < 0L) {
            connectedAt = now
            DiagnosticLog.event("BACKGROUND_OP_START", "op=pid_watchdog stage=monitoring required=${required.size}")
        }
        if (off) { announced = false; unhealthyAt = -1L; degraded = false; attempts = 0; lastAttempt = -1L; return }
        val missing = PidAvailability.missing(required, now, System.currentTimeMillis())
        if (missing.isEmpty() && running) {
            if (degraded) DiagnosticLog.event("PID_AVAILABILITY_RECOVERED",
                "durationMs=${now - unhealthyAt} attempts=$attempts")
            if (!announced) DiagnosticLog.event("BACKGROUND_OP_START", "op=pid_watchdog stage=first_healthy required=${required.size}")
            if (!announced || degraded) sound(true)
            announced = true; degraded = false; unhealthyAt = -1L; attempts = 0
            lastMissing = emptySet()
            return
        }
        if (missing.isEmpty()) return
        if (unhealthyAt < 0L) unhealthyAt = now
        if (now - connectedAt < 30_000L || now - unhealthyAt < 30_000L) return
        if (!degraded) {
            degraded = true
            DiagnosticLog.event("PID_AVAILABILITY_DEGRADED", "missing=${missing.joinToString(";")} durationMs=${now - unhealthyAt}")
            sound(false)
        } else if (lastMissing != missing) {
            DiagnosticLog.event("PID_AVAILABILITY_CHANGED", "missing=${missing.joinToString(";")}")
        }
        lastMissing = missing
        if (attempts < 3 && (lastAttempt < 0L || now - lastAttempt >= 120_000L)) {
            lastAttempt = now
            attempts++
            recover(attempts, missing)
        }
    }
}
