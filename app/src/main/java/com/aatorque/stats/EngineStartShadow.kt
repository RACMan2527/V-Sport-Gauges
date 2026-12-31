package com.aatorque.stats

import kotlin.math.abs

/** Process-local diagnostic evidence only. Never writes session or accounting state. */
internal class EngineStartShadow {
    private var applied: Long? = null
    private var lastApplied: Long? = null
    private var stoppedAt = 0L
    private var start: Long? = null
    private var firstEpoch = 0L
    private var firstPower: Long? = null
    private var moved = false
    private var verdict = "UNDETERMINED"
    private var previous = ""

    fun power(on: Boolean, wall: Long) {
        // Keep the first edge through short USB interruptions. Every edge is still logged.
        if (on) {
            val prior = lastApplied
            applied = if (prior != null && wall - prior in 0L..3000L) prior else wall
            lastApplied = applied
        } else applied = null
    }

    fun observe(wall: Long, epoch: Long, state: String, confirmedOff: Boolean,
                mode: Int?, rpm: Int?, stationary: Boolean?, startWall: Long?,
                legacy: Boolean? = null): String? {
        if (confirmedOff && state == "OFF" && stoppedAt == 0L) {
            stoppedAt = wall
            start = null
            moved = false
            verdict = "UNDETERMINED"
        }
        val running = state == "RUNNING" && epoch > 0L
        val valid = running && startWall != null && startWall in 1L..wall &&
            (stoppedAt == 0L || startWall >= stoppedAt - 2000L)
        if (valid && startWall != null) {
            val prior = start
            if (prior == null || startWall > prior + 5000L) {
                start = startWall
                stoppedAt = 0L
                firstEpoch = epoch
                firstPower = applied
                moved = (prior == null && moved) || stationary == false
                verdict = "UNDETERMINED"
            }
            if (verdict == "UNDETERMINED" && abs(startWall - (start ?: startWall)) <= 5000L) {
                val lead = firstEpoch - startWall
                val powerLead = firstPower?.minus(startWall)
                verdict = when {
                    moved || stationary == false -> "ALREADY_RUNNING"
                    lead <= 10000L -> "OBSERVED_START"
                    stationary == true && lead in 60000L..900000L &&
                        powerLead != null && powerLead in 60000L..900000L &&
                        (firstPower ?: Long.MAX_VALUE) <= firstEpoch -> "PROBABLE_REMOTE"
                    else -> "UNDETERMINED"
                }
            }
        }
        if (running && stationary == false) moved = true
        val electrical = when (mode) {
            0 -> "OFF"
            1 -> "ACC"
            2 -> "RUN"
            3 -> "POSSIBLE_START"
            4 -> "PROPULSION"
            else -> "UNKNOWN"
        }
        val physical = when {
            state == "DISCONNECTED" -> "DISCONNECTED"
            running -> "RUNNING"
            confirmedOff -> "STOPPED"
            mode == 3 -> "POSSIBLE_START"
            rpm == null -> "NO_FRESH_RPM"
            else -> "UNCONFIRMED"
        }
        val same = valid && startWall != null && start?.let { abs(startWall - it) <= 5000L } == true
        val origin = if (same) verdict else "UNDETERMINED"
        val key = "epoch=$epoch electrical=$electrical physical=$physical active=$state " +
            "origin=$origin reconnect=${same && epoch != firstEpoch} startWall=$start"
        if (key == previous && legacy == null) return null
        previous = key
        return "$key stationary=$stationary rpm=$rpm mode=$mode legacyRuntimeConfirmed=$legacy " +
            "powerWall=$firstPower powerLeadMs=${start?.let { firstPower?.minus(it) }} " +
            "ecuLeadMs=${start?.let { firstEpoch - it }}"
    }
}

internal object EngineStartDiagnostics {
    private val shadow = EngineStartShadow()

    fun power(before: Boolean?, on: Boolean, plugged: Int?, status: Int?) {
        val wall = System.currentTimeMillis()
        val now = android.os.SystemClock.elapsedRealtime()
        if (before != null) synchronized(shadow) { shadow.power(on, wall) }
        val ignition = NativeFeed.ignition
        val epoch = EngineState.connectionStartedAt()
        val runtime = EngineRuntimeEvidence.current(epoch)
        DiagnosticLog.event("ENGINE_POWER", "wall=$wall before=$before on=$on plugged=$plugged status=$status " +
            "epoch=$epoch active=${EngineState.state(now)} stop=${EngineState.stopReason()} " +
            "mode=${ignition?.byte} ageMs=${ignition?.let { now - it.at }} rpm=${EngineState.diagnosticRpm(now)} " +
            "runtimeSeconds=${runtime?.seconds} token=${runtime?.token}")
    }

    fun sample(stationary: Boolean?, legacy: Boolean? = null) {
        val now = android.os.SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val epoch = EngineState.connectionStartedAt()
        val state = EngineState.state(now).name
        val stopped = EngineState.stopReason() == "OFF_CONFIRMED"
        val mode = NativeFeed.freshIgnition(now)?.byte
        val rpm = EngineState.diagnosticRpm(now)
        val runtime = EngineRuntimeEvidence.current(epoch)?.takeIf {
            it.increasing && !it.saturated && it.seconds > 0L &&
                now - it.observedElapsed + it.sourceAgeMs in 0L..7000L
        }
        val line = synchronized(shadow) {
            shadow.observe(wall, epoch, state, stopped, mode, rpm, stationary, runtime?.startWall, legacy)
        }
        if (line != null) DiagnosticLog.event("ENGINE_START_SHADOW", "$line runtimeSeconds=${runtime?.seconds}")
    }
}
