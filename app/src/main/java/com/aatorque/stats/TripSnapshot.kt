package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService

/** Single immutable batch of Torque-owned trip readings, independent of APL. */
object TripSnapshot {
    const val TIME = "ff1266,0"
    const val TIME_MAX = PidValidationOverrides.TRIP_TIME_MAX
    val ids: Array<String> get() = arrayOf("ff1204,0", "ff1205,0", TIME, "ff1271,0", "ff125d,0")
    fun maximum(pid: String): Double = when (pid) {
        TIME -> TIME_MAX
        "ff1205,0" -> 1000.0
        else -> 1_000_000.0
    }
    /** Validate the returned counter independently of whether its source has advanced. */
    fun validResponse(value: Double?, token: Long, maximum: Double, wall: Long,
                      priorValue: Double?, priorToken: Long?): Boolean =
        value != null && value.isFinite() && value in 0.0..maximum && token > 0L &&
            (token < 1_000_000_000_000L || token <= wall) &&
            (priorToken == null || priorToken != token || priorValue == value)
    data class Reading(val value: Double, val token: Long)
    private data class Batch(val binder: android.os.IBinder, val at: Long, val readings: Map<String, Reading>)
    @Volatile private var batch: Batch? = null
    fun publish(ts: ITorqueService, now: Long, readings: Map<String, Reading>) {
        batch = Batch(ts.asBinder(), now, readings.toMap())
    }
    fun clear() { batch = null }
    fun owns(pid: String): Boolean = pid in ids
    fun read(ts: ITorqueService, pid: String): Reading? {
        val b = batch ?: return null
        if (b.binder != ts.asBinder() || SystemClock.elapsedRealtime() - b.at !in 0L..5000L) return null
        return b.readings[pid]
    }
}
