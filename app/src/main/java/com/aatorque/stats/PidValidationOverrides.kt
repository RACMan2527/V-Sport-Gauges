package com.aatorque.stats

/** PID-specific bounds when Torque metadata describes a display range rather than a valid data range. */
internal object PidValidationOverrides {
    const val TRIP_TIME_MAX = 100_000_000.0
    const val INSTANT_MPG_MAX = 1_000.0

    private val maximums = mapOf(
        "ff1266,0" to TRIP_TIME_MAX,
        "ff1201,0" to INSTANT_MPG_MAX
    )

    /** Explicit overrides are exact limits. Ordinary metadata keeps its existing tolerance. */
    fun upperBound(pid: String, metadataMaximum: Double?, fallbackMaximum: Double, tolerance: Double): Double =
        maximums[pid] ?: metadataMaximum?.plus(tolerance) ?: fallbackMaximum
}
