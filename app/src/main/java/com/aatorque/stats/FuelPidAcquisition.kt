package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService

/** One session/binder fence shared by the raw batch, retry and display projection. */
internal data class FuelPidEpoch(val binder: Any, val generation: Long?,
                                 val connection: Long, val recovery: Long)

/** The display projection may include an accounting-approved stationary distance.
 * It is NOT another transport observation. Never publish it as a fresh PID read. */
internal class FuelTripProjection {
    private data class Batch(val epoch: FuelPidEpoch, val at: Long,
                             val readings: Map<String, TripSnapshot.Reading>)
    @Volatile private var batch: Batch? = null

    fun publish(epoch: FuelPidEpoch, at: Long, readings: Map<String, TripSnapshot.Reading>) {
        batch = Batch(epoch, at, readings.toMap())
    }
    fun clear() { batch = null }
    fun read(epoch: FuelPidEpoch, at: Long, pid: String): TripSnapshot.Reading? {
        val b = batch ?: return null
        return b.readings[pid].takeIf { b.epoch == epoch && at - b.at in 0L..5000L }
    }
}

/** Keep exact batch shape; a partial response cannot identify individual counters. */
internal object FuelPidBatchPolicy {
    fun normalize(count: Int, values: DoubleArray, tokens: LongArray): Pair<DoubleArray, LongArray> =
        if (values.size == count && tokens.size == count) values to tokens
        else DoubleArray(count) { Double.NaN } to LongArray(count)
}

/** Manager-owned transport and accepted raw data for fuel accounting.
 * The two-second accounting cycle and trip/refill rules remain independent. */
internal class FuelPidAcquisition(private val manager: PidDataManager) {
    companion object {
        const val LEVEL = "2f,0"
        val ids: List<String> = TripSnapshot.ids.toList() + CorePidInventory.RPM + LEVEL
    }
    data class Batch(val epoch: FuelPidEpoch, val values: DoubleArray, val tokens: LongArray, val wall: Long)
    data class Recovery(val value: Double?, val before: Long, val after: Long, val recovered: Boolean)
    private val projection = FuelTripProjection()

    private fun epoch(api: ITorqueService) = FuelPidEpoch(api.asBinder(), PidSampleCache.generation(),
        EngineState.connectionStartedAt(), TorqueRecoveryGate.generation)

    fun current(api: ITorqueService, expected: FuelPidEpoch): Boolean =
        !TorqueRecoveryGate.paused && expected == epoch(api)

    fun readBatch(api: ITorqueService, freshnessMs: Long,
                  prior: (String) -> TripSnapshot.Reading?): Batch? {
        val expected = epoch(api)
        if (!current(api, expected)) return null
        val started = SystemClock.elapsedRealtime()
        val ids = TripSnapshot.ids
        var responseFailed = false
        val values = try { AcquisitionDiagnostics.read(api, ids, "fuel") }
            catch (_: Exception) { responseFailed = true; DoubleArray(0) }
        val tokens = try { TorquePidSource.readUpdateTimes(api, ids) }
            catch (_: Exception) { LongArray(0) }
        val wall = System.currentTimeMillis()
        val observed = SystemClock.elapsedRealtime()
        if (!current(api, expected) || !api.isConnectedToECU) return null
        val (normalizedValues, normalizedTokens) = FuelPidBatchPolicy.normalize(ids.size, values, tokens)
        val correctSize = values.size == ids.size && tokens.size == ids.size
        for (i in ids.indices) {
            val pid = ids[i]
            val raw = normalizedValues[i]
            val token = normalizedTokens[i]
            val previous = prior(pid)
            val valid = TripSnapshot.validResponse(raw, token, TripSnapshot.maximum(pid), wall,
                previous?.value, previous?.token)
            AcquisitionDiagnostics.validated(pid, token, valid, "fuel", freshnessMs)
            val outcome = when {
                valid -> PidDataStore.Outcome.VALID
                responseFailed -> PidDataStore.Outcome.UNRESPONSIVE
                !correctSize || token <= 0L -> PidDataStore.Outcome.MISSING
                else -> PidDataStore.Outcome.INVALID
            }
            publishRaw(expected, pid, started, observed, wall, outcome, raw, token,
                if (valid) null else if (!correctSize) "response_size" else "invalid_trip_response")
        }
        return Batch(expected, normalizedValues, normalizedTokens, wall)
    }

    fun recoverCounter(api: ITorqueService, expected: FuelPidEpoch, pid: String,
                       freshnessMs: Long): Recovery? {
        if (!current(api, expected)) return null
        val started = SystemClock.elapsedRealtime()
        val (before, values, after) = try { manager.readAssociated(api, arrayOf(pid), "fuel") }
            catch (e: Exception) {
                AcquisitionDiagnostics.validated(pid, 0L, false, "fuel", freshnessMs)
                throw e
            }
        val first = before.singleOrNull() ?: 0L
        val value = values.singleOrNull()
        val last = after.singleOrNull() ?: 0L
        val wall = System.currentTimeMillis()
        if (!current(api, expected) || !api.isConnectedToECU) return null
        val valid = FuelReadRecovery.validResponse(value, first, last, wall) &&
            value != null && value in 0.0..TripSnapshot.maximum(pid)
        AcquisitionDiagnostics.validated(pid, last, valid, "fuel", freshnessMs)
        if (valid) publishRaw(expected, pid, started, SystemClock.elapsedRealtime(), wall,
            PidDataStore.Outcome.VALID, value, last, null)
        // An unsuccessful conditional retry does not overwrite the batch's
        // earlier evidence with an unassociated before/after timestamp.
        return Recovery(value, first, last, valid && FuelReadRecovery.usable(value, first, last, wall, freshnessMs))
    }

    private fun publishRaw(expected: FuelPidEpoch, pid: String, started: Long, observed: Long,
                           wall: Long, outcome: PidDataStore.Outcome, value: Double?, token: Long, reason: String?) {
        if (TorqueRecoveryGate.paused || expected.recovery != TorqueRecoveryGate.generation ||
            expected.connection != EngineState.connectionStartedAt()) return
        val session = manager.data.activeSession()?.takeIf { it.generation == expected.generation } ?: return
        manager.data.publish(session, pid, started, observed, wall, outcome,
            value.takeIf { outcome == PidDataStore.Outcome.VALID }, token, reason,
            requireStableValueForToken = true)
    }

    fun publishProjection(api: ITorqueService, expected: FuelPidEpoch, at: Long,
                          readings: Map<String, TripSnapshot.Reading>): Boolean {
        if (!current(api, expected)) return false
        projection.publish(expected, at, readings)
        return true
    }

    fun readProjection(api: ITorqueService, pid: String): TripSnapshot.Reading? =
        if (TorqueRecoveryGate.paused) null else projection.read(epoch(api), SystemClock.elapsedRealtime(), pid)

    fun clearProjection() = projection.clear()

    fun metadata(api: ITorqueService, pid: String): String? =
        TorquePidSource.readMetadata(api, arrayOf(pid)).firstOrNull()
}
