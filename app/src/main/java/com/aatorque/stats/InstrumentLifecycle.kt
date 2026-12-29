package com.aatorque.stats

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData

/** Presentation state only. Updated on the existing service's main-thread check. */
object InstrumentLifecycle {
    private val parked = MutableLiveData(true)
    val isParked: Boolean get() = parked.value == true
    val changes: LiveData<Boolean> get() = parked
    private var parkedRpmToken = 0L

    fun evaluate(connected: Boolean, now: Long, wall: Long = System.currentTimeMillis()) {
        if (!connected) {
            parkedRpmToken = 0L
            transition(true, "ECU_DISCONNECTED")
            return
        }
        // Engine state controls presentation even when no PID session is available.
        // A communicating ECU can keep returning valid zero RPM throughout ACC.
        val engine = EngineState.state(now)
        val acc = engine != EngineState.State.RUNNING && EngineState.accConfirmed()
        val samples = PidSampleCache.generation()?.let { PidSampleCache.coreSnapshot(it) }
        // Preserve the controller's loss-of-signal check if the display parks
        // before the last live samples have had time to expire.
        if (samples != null && (!isParked || parkedRpmToken != 0L) &&
            !EngineState.stoppedForDisplay() && EngineState.shutdownEvidence(samples, now, wall)) {
            parkedRpmToken = samples.lastUsable[CorePidInventory.RPM]?.sourceToken ?: 0L
            EngineState.markInferredStopped()
            transition(true, "SHUTDOWN_INFERRED")
            return
        }
        if (engine == EngineState.State.OFF || engine == EngineState.State.DISCONNECTED || acc) {
            if (!isParked) {
                parkedRpmToken = samples?.lastUsable?.get(CorePidInventory.RPM)?.sourceToken ?: 0L
                transition(true, if (acc) "ACC" else "ENGINE_$engine")
            }
            return
        }
        if (samples == null) return
        if (isParked) {
            if (engine != EngineState.State.RUNNING) return
            val rpm = samples.latest[CorePidInventory.RPM] ?: return
            if (freshParkingRpm(rpm, EngineState.connectionStartedAt(), parkedRpmToken, now, wall)) {
                transition(false, "FRESH_RPM rpm=${rpm.value}")
            }
        }
    }

    private fun transition(value: Boolean, reason: String) {
        if (isParked == value) return
        parked.value = value
        DiagnosticLog.event("INSTRUMENT_STATE", "${if (value) "PARKED" else "LIVE"} reason=$reason")
    }
}

/** Pure eligibility check, shared by the real lifecycle and regression tests. */
internal fun freshParkingRpm(rpm: PidSampleCache.Sample, connectionWall: Long,
                             parkedRpmToken: Long, now: Long, wall: Long): Boolean =
    rpm.quality != PidValidator.Quality.SUSPECT &&
        rpm.value?.let { it > 0.0 && it <= 7000.0 } == true &&
        rpm.sourceToken >= connectionWall &&
        rpm.sourceToken >= 1_000_000_000_000L &&
        rpm.sourceToken > parkedRpmToken &&
        !PidValidator.sourceExpired(CorePidInventory.RPM, rpm.sourceToken, now, wall)
