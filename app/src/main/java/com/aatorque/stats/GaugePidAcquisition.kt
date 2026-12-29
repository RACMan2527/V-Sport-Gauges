package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import timber.log.Timber

/** Raw validated observation, shared by every gauge using the same PID.
 * Conversion, modifiers, peaks and screen updates remain per gauge. */
internal data class GaugePidObservation(
    val value: Double?,
    val quality: PidValidator.Result,
    val responseMs: Long?,
    val generation: Long?,
    val recoveryEpoch: Long
)

/** Reconcile preliminary gauge validation with the same canonical publication.
 * A repeated valid cached token is not a communication failure. */
internal fun canonicalGaugeQuality(quality: PidValidator.Result, outcome: PidDataStore.Outcome): PidValidator.Result =
    if (outcome == PidDataStore.Outcome.VALID || quality.quality == PidValidator.Quality.SUSPECT) quality
    else PidValidator.Result(PidValidator.Quality.SUSPECT, quality.updateTime,
        requestFailed = outcome == PidDataStore.Outcome.UNRESPONSIVE, suspectReason = "canonical_rejected")

internal class GaugePidAcquisition(
    private val manager: PidDataManager,
    private val coordinator: PidReadCoordinator<GaugePidObservation?>
) {
    fun read(api: ITorqueService, pid: String, owner: String, periodMs: Long,
             producer: String = "gauge", normalGauge: Boolean = true):
        PidReadCoordinator.Access<GaugePidObservation?> {
        val generation = PidSampleCache.generation()
        val session = manager.data.activeSession()?.takeIf { it.generation == generation }
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        val fromTrip = TripSnapshot.owns(pid) && FuelMonitor.active()
        return coordinator.read(pid, api.asBinder(), generation, connection, recovery, fromTrip,
            periodMs, SystemClock::elapsedRealtime, onBusy = if (normalGauge) ({ null }) else null) acquire@ { started ->
            // The caller already holds the recovery gate. Reject a superseded session
            // before acquisition and again before publication.
            fun current(): Boolean = PidSampleCache.generation() == generation &&
                TorqueRecoveryGate.generation == recovery &&
                EngineState.connectionStartedAt() == connection
            if (!current()) return@acquire null
            val shared = if (fromTrip) TripSnapshot.read(api, pid) ?: return@acquire null else null
            // A new Native slot has no sample during ECU qualification. Keep it waiting.
            // Once it has delivered a sample, missing data must reach normal validation
            // so the current reading is revoked without erasing the last usable reading.
            if (api is NativeSource && shared == null && session != null &&
                NativeSource.batch?.hasSample(pid) == false &&
                manager.data.state(session,pid)?.lastUsable == null) return@acquire null
            if (shared == null) PidSampleCache.request(generation, pid, producer, started)
            var responseMs: Long? = null
            try {
                val raw = if (shared != null) shared.value else {
                    try {
                        AcquisitionDiagnostics.read(api, arrayOf(pid), owner).firstOrNull()
                    } finally {
                        responseMs = SystemClock.elapsedRealtime() - started
                    }
                }
                if (!current() || !api.isConnectedToECU) return@acquire null
                var quality = if (raw == null)
                    PidValidator.Result(PidValidator.Quality.SUSPECT, 0L, true, "response_size")
                else PidValidator.inspect(api, pid, raw,
                    minimum = if (pid == CorePidInventory.RPM || pid == FuelPidAcquisition.LEVEL) 0.0 else Double.NEGATIVE_INFINITY,
                    maximum = when (pid) {
                        CorePidInventory.RPM -> 7000.0
                        FuelPidAcquisition.LEVEL -> 100.0
                        else -> Double.POSITIVE_INFINITY
                    },
                    consumer = "gauge_manager", suppliedTimestamp = shared?.token, record = shared == null)
                if (!current() || !api.isConnectedToECU) return@acquire null
                val observed = SystemClock.elapsedRealtime()
                val wall = System.currentTimeMillis()
                if (shared == null && generation != null && pid in AplPidInventory.ids) {
                    val accepted = PidSampleCache.publish(generation, pid, raw, quality.updateTime, quality.quality,
                        observed, wall, quality.suspectReason, requestedAtMs = started)
                        ?: return@acquire null
                    if (accepted.quality == PidValidator.Quality.SUSPECT && quality.quality != PidValidator.Quality.SUSPECT)
                        quality = PidValidator.Result(PidValidator.Quality.SUSPECT, accepted.sourceToken,
                            suspectReason = accepted.suspectReason ?: "canonical_rejected")
                }
                val usable = quality.quality != PidValidator.Quality.SUSPECT
                if (pid == AplPidInventory.RPM && usable)
                    EngineState.observe(raw, quality.updateTime, observed, wall)
                // The compatibility projection already publishes all core/APL observations.
                // Other requested physical gauge PIDs get their own manager entry.
                if (shared == null && session != null && pid !in AplPidInventory.ids) {
                    val outcome = manager.data.publishOutcome(session, pid, started, observed, wall,
                        if (usable) PidDataStore.Outcome.VALID
                        else if (quality.requestFailed && raw != null) PidDataStore.Outcome.UNRESPONSIVE
                        else if ((quality.suspectReason == "response_size" || quality.suspectReason == "missing_timestamp")) PidDataStore.Outcome.MISSING
                        else PidDataStore.Outcome.INVALID,
                        if (usable) raw else null, quality.updateTime, quality.suspectReason)
                        ?: return@acquire null
                    quality = canonicalGaugeQuality(quality, outcome)
                }
                GaugePidObservation(raw, quality, responseMs, generation, recovery)
            } catch (e: Exception) {
                if (!runCatching { current() && api.isConnectedToECU }.getOrDefault(false)) return@acquire null
                Timber.w(e, "Gauge PID acquisition failed: %s", pid)
                val quality = PidValidator.Result(PidValidator.Quality.SUSPECT, 0L, true,
                    "exception_${e.javaClass.simpleName}")
                val observed = SystemClock.elapsedRealtime()
                val wall = System.currentTimeMillis()
                if (shared == null && pid in AplPidInventory.ids)
                    PidSampleCache.publish(generation, pid, null, 0L, quality.quality, observed, wall,
                        quality.suspectReason, requestedAtMs = started)
                else if (shared == null && session != null) manager.data.publish(session, pid, started, observed, wall,
                    PidDataStore.Outcome.UNRESPONSIVE, reason = quality.suspectReason)
                GaugePidObservation(null, quality, responseMs, generation, recovery)
            }
        }
    }
}
