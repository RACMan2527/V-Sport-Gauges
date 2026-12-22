package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.Locale

/** Optional startup evidence. Never a core/APL requirement or an engine-state override. */
internal class EngineRuntimePolicy {
    private var epoch = 0L
    private var lastAttempt = Long.MIN_VALUE
    private var firstAttempt = 0L
    private var runningAt: Long? = null
    private var finalAttempts = 0
    private var finished = false
    private var stopped = false
    private var offAttempts = 0

    fun due(connectionEpoch: Long, now: Long, engine: EngineState.State, runtimeOnly: Boolean = false): Boolean {
        if (connectionEpoch <= 0L || engine == EngineState.State.DISCONNECTED) return false
        if (epoch != connectionEpoch) {
            reset(connectionEpoch)
        }
        if (engine == EngineState.State.OFF) {
            if (!stopped) {
                reset(connectionEpoch)
                stopped = true
            }
            // Two initial reads establish a frozen counter; sparse refreshes
            // subsequently renew ACC evidence without high-frequency polling.
            val interval = if (offAttempts < 2) 5_000L else 30_000L
            if (lastAttempt != Long.MIN_VALUE && now - lastAttempt < interval) return false
            lastAttempt = now
            offAttempts++
            return true
        }
        if (stopped) stopped = false
        if (finished && !runtimeOnly) return false
        if (engine == EngineState.State.RUNNING && runningAt == null) runningAt = now
        if (runningAt != null && finalAttempts >= 3 && !runtimeOnly) return false
        if (runningAt == null && lastAttempt != Long.MIN_VALUE && now - firstAttempt >= 900_000L) return false
        if (lastAttempt != Long.MIN_VALUE && now - lastAttempt < 5_000L) return false
        if (lastAttempt == Long.MIN_VALUE) firstAttempt = now
        lastAttempt = now
        if (runningAt != null && !runtimeOnly) finalAttempts++
        return true
    }
    fun accepted(engine: EngineState.State, seconds: Long, increasing: Boolean) {
        if (engine == EngineState.State.RUNNING && seconds > 0L && increasing) finished = true
    }
    private fun reset(connectionEpoch: Long) {
        epoch = connectionEpoch
        lastAttempt = Long.MIN_VALUE
        firstAttempt = 0L
        runningAt = null
        finalAttempts = 0
        finished = false
        stopped = false
        offAttempts = 0
    }
}

internal object EngineRuntimeEvidence {
    const val PID = "1f,0"
    const val MAX_SECONDS = 65_535L
    const val SIGNIFICANT_MS = 10_000L
    // Runtime is optional, polled every five seconds; Torque may cache it longer than core RPM.
    const val MAX_SOURCE_AGE_MS = 5_000L
    data class Reading(val epoch: Long, val seconds: Long, val token: Long,
                       val observedElapsed: Long, val sourceAgeMs: Long, val increasing: Boolean) {
        val startWall: Long get() = token - seconds * 1000L
        val saturated: Boolean get() = seconds == MAX_SECONDS
    }
    @Volatile private var latest: Reading? = null
    fun current(epoch: Long): Reading? = latest?.takeIf { epoch > 0L && it.epoch == epoch }
    fun clear(epoch: Long) { if (latest?.epoch == epoch) latest = null }
    fun publish(reading: Reading) { latest = reading }
    fun validResponse(value: Double?, before: Long, after: Long, epoch: Long, wall: Long): Boolean =
        value != null && value.isFinite() && value in 0.0..MAX_SECONDS.toDouble() &&
            value == value.toLong().toDouble() && before == after &&
            epoch > 0L && after >= 1_000_000_000_000L && after >= epoch &&
            after <= wall
    fun valid(value: Double?, before: Long, after: Long, epoch: Long, wall: Long): Boolean =
        validResponse(value, before, after, epoch, wall) && wall - after <= MAX_SOURCE_AGE_MS
    fun increasing(previous: Reading?, seconds: Long, token: Long): Boolean =
        previous != null && token > previous.token && seconds > previous.seconds &&
            kotlin.math.abs((seconds - previous.seconds) * 1000L - (token - previous.token)) <= 2000L
    fun display(epoch: Long, engine: EngineState.State, now: Long): String {
        val r = current(epoch) ?: return "—"
        if (engine == EngineState.State.OFF || engine == EngineState.State.DISCONNECTED || r.seconds == 0L) return "—"
        val age = (now - r.observedElapsed + r.sourceAgeMs).coerceAtLeast(0L)
        if (engine == EngineState.State.UNKNOWN && (!r.increasing || age > 10_000L)) return "—"
        val seconds = (r.seconds + age / 1000L).coerceAtMost(MAX_SECONDS)
        return String.format(Locale.US, "%s%02d:%02d:%02d", if (seconds == MAX_SECONDS) ">=" else "~",
            seconds / 3600L, (seconds / 60L) % 60L, seconds % 60L)
    }
}

/** Called after existing core acquisition on its worker; no new worker or UI IPC. */
internal class EngineRuntimeProbe {
    private val policy = EngineRuntimePolicy()
    private var metadataEpoch = 0L
    private var metadataVerified = false
    private var metadataReported = false

    fun poll(ts: ITorqueService, epoch: Long, engine: EngineState.State,
             stillCurrent: () -> Boolean) {
        if (epoch <= 0L) return
        // Both confirmed and inferred OFF are recognized by the shared engine state.
        // Preserve the previous fresh runtime sample for bounded OFF-state
        // comparison; stale samples are still rejected by source timestamps.
        val now = SystemClock.elapsedRealtime()
        // Gate before the binder connection check: normal driving adds no Torque IPC.
        val runtimeOnly = !EngineState.hasFreshRpm(now)
        if (!policy.due(epoch, now, engine, runtimeOnly) || !stillCurrent()) return
        if (metadataEpoch != epoch) {
            metadataEpoch = epoch
            metadataVerified = false
            metadataReported = false
        }
        val ids = arrayOf(EngineRuntimeEvidence.PID)
        try {
            if (!metadataVerified) {
                val fields = TorquePidSource.readMetadata(ts, ids).singleOrNull()?.split(",")
                val name = fields?.take(2)?.joinToString(" ")?.lowercase(Locale.US).orEmpty()
                val unit = fields?.getOrNull(2)?.trim()?.lowercase(Locale.US).orEmpty()
                metadataVerified = name.contains("engine") && name.contains("run") && name.contains("time") &&
                    unit in setOf("s", "sec", "secs", "second", "seconds")
                if (!metadataReported || metadataVerified) {
                    DiagnosticLog.event("ENGINE_RUNTIME_PID_CHECK",
                        "pid=${ids[0]} epoch=$epoch name=$name unit=$unit supported=$metadataVerified")
                    metadataReported = true
                }
                if (!metadataVerified) return
            }
            if (!stillCurrent()) return
            val before = TorquePidSource.readUpdateTimes(ts, ids).singleOrNull() ?: 0L
            val value = AcquisitionDiagnostics.read(ts, ids, "engine_runtime").singleOrNull()
            val after = TorquePidSource.readUpdateTimes(ts, ids).singleOrNull() ?: 0L
            val wall = System.currentTimeMillis()
            if (!stillCurrent()) return
            AcquisitionDiagnostics.validated(ids[0], after, EngineRuntimeEvidence.validResponse(value, before, after, epoch, wall), "engine_runtime", EngineRuntimeEvidence.MAX_SOURCE_AGE_MS)
            if (!EngineRuntimeEvidence.valid(value, before, after, epoch, wall)) {
                DiagnosticLog.event("ENGINE_RUNTIME_UNAVAILABLE",
                    "epoch=$epoch engine=$engine raw=$value before=$before after=$after ageMs=${wall - after}")
                return
            }
            val seconds = value!!.toLong()
            val previous = EngineRuntimeEvidence.current(epoch)
            if (previous != null && after <= previous.token) return
            val increasing = EngineRuntimeEvidence.increasing(previous, seconds, after)
            val r = EngineRuntimeEvidence.Reading(epoch, seconds, after, SystemClock.elapsedRealtime(), wall - after, increasing)
            EngineRuntimeEvidence.publish(r)
            // Classify fresh runtime evidence without modifying fuel accounting.
            // The ECU is responding here
            // because this fresh runtime PID came from the active Torque connection.
            val mode = RuntimeEngineClassifier.mode(previous, r, ecuResponding = true,
                rpmRunning = engine == EngineState.State.RUNNING)
            EngineState.observeRuntimeMode(epoch, mode, r, SystemClock.elapsedRealtime())
            val shutdownCandidate = mode == RuntimeEngineClassifier.Mode.OFF_ACC &&
                EngineState.observeRuntimeShutdownCandidate(epoch, r, SystemClock.elapsedRealtime())
            val runtimePromoted = mode == RuntimeEngineClassifier.Mode.RUNNING &&
                EngineState.observeRuntimeRunning(epoch, r, SystemClock.elapsedRealtime())
            DiagnosticLog.event("ENGINE_RUNTIME_MODE_OBSERVED",
                "epoch=$epoch mode=$mode rpmState=$engine seconds=$seconds " +
                    "previousSeconds=${previous?.seconds} token=$after previousToken=${previous?.token} " +
                    "sourceAgeMs=${r.sourceAgeMs} applied=$runtimePromoted shutdownCandidate=$shutdownCandidate stopReason=${EngineState.stopReason()}")
            AcquisitionDiagnostics.fresh(ids[0], after, true, "engine_runtime")
            policy.accepted(engine, seconds, increasing)
            if (increasing && !r.saturated && engine == EngineState.State.RUNNING)
                EngineSessionHistory.runtimeRunning(r.startWall, r.token)
            val beforeConnection = epoch - r.startWall
            val classification = when {
                r.saturated -> "saturated"
                seconds == 0L -> "zero"
                beforeConnection > 900_000L -> "predates_remote_window"
                engine == EngineState.State.UNKNOWN && increasing -> "running_evidence_rpm_unknown"
                engine == EngineState.State.RUNNING && beforeConnection >= EngineRuntimeEvidence.SIGNIFICANT_MS -> "startup_predates_connection"
                else -> "runtime_observed"
            }
            DiagnosticLog.event("ENGINE_RUNTIME_SAMPLE",
                "epoch=$epoch engine=$engine seconds=$seconds token=$after startWall=${r.startWall} " +
                    "beforeConnectionMs=$beforeConnection increasing=$increasing qualification=$classification accounting=diagnostic_only")
        } catch (e: Exception) {
            if (stillCurrent()) DiagnosticLog.event("ENGINE_RUNTIME_UNAVAILABLE",
                "epoch=$epoch engine=$engine error=${e.javaClass.simpleName}")
        }
    }
}
