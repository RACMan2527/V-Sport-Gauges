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
        val generation = PidSampleCache.generation() ?: return
        val samples = PidSampleCache.coreSnapshot(generation)
        if (isParked) {
            val rpm = samples.latest[CorePidInventory.RPM] ?: return
            if (freshParkingRpm(rpm, EngineState.connectionStartedAt(), parkedRpmToken, now, wall)) {
                transition(false, "FRESH_RPM rpm=${rpm.value}")
            }
        } else if (EngineState.shutdownEvidence(samples, now, wall)) {
            parkedRpmToken = samples.lastUsable[CorePidInventory.RPM]?.sourceToken ?: 0L
            EngineState.markInferredStopped()
            transition(true, "SHUTDOWN_INFERRED")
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
        rpm.value?.let { it in 0.0..7000.0 } == true &&
        rpm.sourceToken >= connectionWall &&
        rpm.sourceToken >= 1_000_000_000_000L &&
        rpm.sourceToken > parkedRpmToken &&
        !PidValidator.sourceExpired(CorePidInventory.RPM, rpm.sourceToken, now, wall)
