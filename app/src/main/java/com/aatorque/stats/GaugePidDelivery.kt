package com.aatorque.stats

/** A single scheduled observation plus connection/measurement context.
 * This object is reused across all consumers of the same physical PID. */
internal data class GaugePidDelivery(
    val connected: Boolean,
    val observation: GaugePidObservation?,
    val periodMs: Long,
    val startedAtMs: Long,
    val acquisitionPerformed: Boolean = false
)

/** One slot's independently retireable demand and callback. */
internal class GaugePidTarget(
    val pid: String,
    val service: TelemetryService,
    val owner: String,
    private val callback: (GaugePidTarget, GaugePidDelivery) -> Unit
) {
    @Volatile var active = true
        private set

    fun retire() { active = false }

    fun deliver(delivery: GaugePidDelivery) {
        if (active) callback(this, delivery)
    }
}
