package com.aatorque.stats

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/** Passive observations from the existing gauge and fuel consumers. */
object PidAvailability {
    private data class Seen(val token: Long, val changedAt: Long, val valid: Boolean, val observedAt: Long, val advancing: Boolean)
    private val samples = ConcurrentHashMap<String, Seen>()
    private val customId = Regex("(?i)(21|22)[0-9a-f]+,[0-9a-f]+")
    private val knownCustom = ConcurrentHashMap.newKeySet<String>()
    fun learnedCustom(): Set<String> = knownCustom.toSet()
    fun restoreLearnedCustom(ids: Set<String>) { knownCustom.addAll(ids.filter { customId.matches(it) }) }
    fun clearConnection() = samples.clear()
    fun observe(pid: String, token: Long, valid: Boolean, now: Long = SystemClock.elapsedRealtime()) {
        samples.compute(pid) { _, old ->
            val advances = valid && old?.valid == true && token > old.token
            if (advances && customId.matches(pid)) knownCustom.add(pid)
            Seen(token, if (old != null && old.token == token) old.changedAt else now,
                valid && token > 0L, now, old?.advancing == true ||
                    advances)
        }
    }
    fun clear() { samples.clear(); knownCustom.clear() }
    /** Only previously advancing GM extended sensors qualify for freeze detection.
     * Do not change general cached-value validity, distance, runtime or fuel counters. */
    fun stalledCustom(required: Set<String>, now: Long, wall: Long): Set<String> =
        required.filterTo(linkedSetOf()) { pid ->
            if (!customId.matches(pid)) return@filterTo false
            val s = samples[pid] ?: return@filterTo false
            (s.advancing || pid in knownCustom) && (!s.valid || now - s.observedAt > 30_000L ||
                now - s.changedAt > 30_000L ||
                (s.token >= 1_000_000_000_000L && wall - s.token > 30_000L))
        }
    fun missing(required: Set<String>, now: Long, wall: Long): Set<String> =
        required.filterTo(linkedSetOf()) { pid ->
            val s = samples[pid] ?: return@filterTo true
            val limit = if (pid.startsWith("ff")) 15_000L else if (pid == "2f,0") 15_000L else 5_000L
            // A recent, valid response demonstrates availability even when its
            // value is cached. Core freshness is still independently required by
            // BackgroundCoreReadiness (and by this fallback for core PIDs).
            val invalidClock = s.token >= 1_000_000_000_000L && s.token > wall
            val coreExpired = pid in CorePidInventory.ids &&
                (now - s.changedAt > limit ||
                    (s.token >= 1_000_000_000_000L && wall - s.token > limit))
            !s.valid || now - s.observedAt > limit || invalidClock || coreExpired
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
    private var inventory = emptySet<String>()

    fun reset(clearObservations: Boolean = true) {
        connectedAt = -1L; unhealthyAt = -1L; lastAttempt = -1L
        attempts = 0; degraded = false; announced = false; lastMissing = emptySet(); inventory = emptySet()
        if (clearObservations) PidAvailability.clearConnection()
    }

    fun update(now: Long, connected: Boolean, running: Boolean, off: Boolean,
               required: Set<String>, sound: (Boolean) -> Unit, recover: (Int, Set<String>) -> Unit,
               observedMissing: Set<String>? = null, recoveryAllowed: Boolean = true, retryEnabled: Boolean = true) {
        if (!connected) { if (connectedAt >= 0L) reset(); return }
        if (inventory != required) {
            reset(clearObservations = false)
            inventory = required
        }
        if (connectedAt < 0L) {
            connectedAt = now
            DiagnosticLog.event("BACKGROUND_OP_START", "op=pid_watchdog stage=monitoring required=${required.size}")
        }
        if (off) { announced = false; unhealthyAt = -1L; degraded = false; attempts = 0; lastAttempt = -1L; return }
        val missing = observedMissing ?: PidAvailability.missing(required, now, System.currentTimeMillis())
        if (missing.isEmpty()) {
            if (degraded) DiagnosticLog.event("PID_AVAILABILITY_RECOVERED",
                "durationMs=${now - unhealthyAt} attempts=$attempts")
            if (!announced) DiagnosticLog.event("BACKGROUND_OP_START", "op=pid_watchdog stage=first_healthy required=${required.size}")
            if (running && (!announced || degraded)) sound(true)
            announced = true; degraded = false; unhealthyAt = -1L; attempts = 0
            lastMissing = emptySet()
            return
        }
        if (unhealthyAt < 0L) unhealthyAt = now
        if (now - connectedAt < 30_000L || now - unhealthyAt < 30_000L) return
        if (!degraded) {
            degraded = true
            DiagnosticLog.event("PID_AVAILABILITY_DEGRADED", "missing=${missing.joinToString(";")} durationMs=${now - unhealthyAt}")
            if (recoveryAllowed) sound(false)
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
