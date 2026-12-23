package com.aatorque.stats

import org.prowl.torque.remote.ITorqueService

/** Trip counter identities and accounting validation; projection is owned by PidDataManager. */
object TripSnapshot {
    const val TIME = "ff1266,0"
    const val TIME_MAX = PidValidationOverrides.TRIP_TIME_MAX
    private val counterIds = arrayOf("ff1204,0", "ff1205,0", TIME, "ff1271,0", "ff125d,0")
    val ids: Array<String> get() = counterIds.copyOf()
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
    fun owns(pid: String): Boolean = pid in counterIds
    fun read(ts: ITorqueService, pid: String): Reading? =
        PidDataManager.process.fuel.readProjection(ts, pid)
}
