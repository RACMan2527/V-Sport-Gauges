package com.aatorque.stats

/** Consumer-specific eligibility, not a source cadence/degradation score. */
internal object SpecializedCorePidPolicy {
    const val MAX_SOURCE_AGE_MS = 2000L

    fun age(token: Long, wall: Long): Long? =
        if (token <= 0L || token > wall) null else wall - token

    fun runningRpm(value: Double?, token: Long, wall: Long,
                   initialValue: Double? = null, initialToken: Long? = null): Boolean =
        value != null && value.isFinite() && value > 300.0 && value <= 7000.0 &&
            age(token, wall)?.let { it <= MAX_SOURCE_AGE_MS } == true &&
            (initialValue == null || value != initialValue) &&
            (initialToken == null || token != initialToken)

    fun speedMph(value: Double?, token: Long, unit: String?, connection: Long, wall: Long): Double? {
        if (value == null || !value.isFinite() || value !in 0.0..255.0 ||
            !BackgroundCoreReadiness.current(token, connection, wall)) return null
        return when (unit?.trim()?.lowercase(java.util.Locale.US)) {
            "km/h", "kph", "kmh" -> value / 1.609344
            "mph" -> value
            else -> null
        }
    }

    /** Only an accepted observation of the current session can avoid a read.
     * A recently delivered unchanged source token is perfectly usable. */
    fun reusable(state: PidDataStore.State?, now: Long, wall: Long,
                 maxObservationAgeMs: Long, recoveryResumedAtMs: Long): PidDataStore.Reading? {
        if (state == null || state.lastObservedAtMs <= recoveryResumedAtMs ||
            now - state.lastObservedAtMs !in 0L..maxObservationAgeMs) return null
        val reading = state.currentReading ?: return null
        return reading.takeIf { age(it.sourceToken, wall)?.let { age -> age <= MAX_SOURCE_AGE_MS } == true }
    }
}

/** Temporary, conditional consumers; neither owns a periodic PID worker. */
internal enum class SpecializedCoreRequest(val pid: String, val owner: String, val producer: String) {
    RPM_MINIMUM(CorePidInventory.RPM, "minimum", "minimum"),
    LIMIT_DELTA(CorePidInventory.OBD_SPEED, "limit_delta", "gauge")
}

internal data class SpecializedCoreReading(
    val value: Double?,
    val sourceToken: Long,
    val usable: Boolean,
    val responseMs: Long? = null,
    val requestFailed: Boolean = false,
    val generation: Long?,
    val connectionEpoch: Long,
    val recoveryEpoch: Long
) {
    fun sameSessionAs(other: SpecializedCoreReading): Boolean =
        generation == other.generation && connectionEpoch == other.connectionEpoch &&
            recoveryEpoch == other.recoveryEpoch
}
