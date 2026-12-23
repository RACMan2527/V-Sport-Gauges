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

internal class GaugePidAcquisition(
    private val manager: PidDataManager,
    private val coordinator: GaugePidReadCoordinator<GaugePidObservation?>
) {
    fun read(api: ITorqueService, pid: String, owner: String, periodMs: Long,
             producer: String = "gauge", normalGauge: Boolean = true):
        GaugePidReadCoordinator.Access<GaugePidObservation?> {
        val generation = PidSampleCache.generation()
        val session = manager.data.activeSession()?.takeIf { it.generation == generation }
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        val fromTrip = TripSnapshot.owns(pid) && FuelMonitor.active()
        return coordinator.read(pid, api.asBinder(), generation, connection, recovery, fromTrip,
            periodMs, SystemClock::elapsedRealtime) acquire@ { started ->
            // The caller already holds the recovery gate. Reject a superseded session
            // before acquisition and again before publication.
            fun current(): Boolean = PidSampleCache.generation() == generation &&
                TorqueRecoveryGate.generation == recovery &&
                EngineState.connectionStartedAt() == connection
            if (!current()) return@acquire null
            val shared = if (fromTrip) TripSnapshot.read(api, pid) ?: return@acquire null else null
            if (shared == null) PidSampleCache.request(generation, pid, producer, started)
            var result: PidValidator.Result? = null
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
                val quality = if (raw == null)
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
                result = quality
                val observed = SystemClock.elapsedRealtime()
                val wall = System.currentTimeMillis()
                val usable = quality.quality != PidValidator.Quality.SUSPECT
                if (pid == AplPidInventory.RPM && usable)
                    EngineState.observe(raw, quality.updateTime, observed, wall)
                if (shared == null) PidSampleCache.publish(generation, pid, raw, quality.updateTime, quality.quality,
                    observed, wall, quality.suspectReason, requestedAtMs = started)
                // The legacy compatibility cache already publishes core observations.
                // All other requested physical gauge PIDs get their own manager entry.
                if (shared == null && session != null && pid !in CorePidInventory.ids) {
                    manager.data.publish(session, pid, started, observed, wall,
                        if (usable) PidDataStore.Outcome.VALID
                        else if (quality.requestFailed && raw != null) PidDataStore.Outcome.UNRESPONSIVE
                        else if ((quality.suspectReason == "response_size" || quality.suspectReason == "missing_timestamp")) PidDataStore.Outcome.MISSING
                        else PidDataStore.Outcome.INVALID,
                        if (usable) raw else null, quality.updateTime, quality.suspectReason)
                }
                if (shared == null) {
                    if (owner == "fuel" && pid == FuelPidAcquisition.LEVEL)
                        AcquisitionDiagnostics.validated(pid, quality.updateTime, usable, owner, 15_000L)
                    AcquisitionDiagnostics.fresh(pid, quality.updateTime, usable, owner)
                }
                GaugePidObservation(raw, quality, responseMs, generation, recovery)
            } catch (e: Exception) {
                if (!runCatching { current() && api.isConnectedToECU }.getOrDefault(false)) return@acquire null
                Timber.w(e, "Gauge PID acquisition failed: %s", pid)
                val quality = PidValidator.Result(PidValidator.Quality.SUSPECT, 0L, true,
                    "exception_${e.javaClass.simpleName}")
                val observed = SystemClock.elapsedRealtime()
                val wall = System.currentTimeMillis()
                if (shared == null && pid in CorePidInventory.ids)
                    PidSampleCache.publish(generation, pid, null, 0L, quality.quality, observed, wall,
                        quality.suspectReason, requestedAtMs = started)
                else if (shared == null && session != null) manager.data.publish(session, pid, started, observed, wall,
                    PidDataStore.Outcome.UNRESPONSIVE, reason = quality.suspectReason)
                GaugePidObservation(null, quality, responseMs, generation, recovery)
            } finally {
                if (shared == null) {
                    val duration = SystemClock.elapsedRealtime() - started
                    PidSampleCache.completed(generation, pid, duration)
                    if (normalGauge && generation != null && PidSampleCache.generation() == generation) {
                        val checked = result
                        val usable = checked != null && checked.quality != PidValidator.Quality.SUSPECT
                        AplPollingGuard.observeGauge("manager:$pid", duration, usable,
                            usable && PidValidator.sourceExpired(pid, checked!!.updateTime))
                    }
                }
            }
        }
    }
}
