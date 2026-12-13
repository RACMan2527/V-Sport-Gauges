package com.aatorque.stats

/**
 * Startup-only shadow accounting. Requires a witnessed disconnected interval,
 * never assumes charging means running, and never changes actual tank totals.
 * A recovered cumulative counter is reported, not blindly subtracted: its
 * coverage of the missing interval is not established by the Torque API.
 */
internal class RemoteStartFuelEstimate {
    companion object {
        const val GALLONS_PER_MINUTE = 0.014
        const val MAX_DURATION_MS = 900_000L
    }
    data class Result(val reason: String, val durationMs: Long, val gallons: Double,
                      val runningConfirmed: Boolean, val recoveredGallons: Double?)
    private var armed = false
    private var session = 0L
    private var started: Long? = null
    private var last = 0L
    private var running = false
    private var done = false
    private var firstFuelAt: Long? = null
    private var firstRecoveredGallons: Double? = null

    fun reset() {
        armed = false
        session = 0L
        started = null
        last = 0L
        running = false
        done = false
        firstFuelAt = null
        firstRecoveredGallons = null
    }

    fun disconnected(now: Long): Result? {
        val result = finish("connection_lost")
        reset()
        armed = true
        return result
    }

    fun observe(now: Long, connectionEpoch: Long, freshZero: Boolean, runningConfirmed: Boolean,
                engineOff: Boolean, cumulativeGallons: Double?, flowAvailable: Boolean): Result? {
        if (connectionEpoch <= 0L) return null
        if (session != connectionEpoch) {
            val old = finish("session_changed")
            session = connectionEpoch
            started = if (armed) now else null
            armed = false
            last = now
            running = false
            done = started == null
            firstFuelAt = null
            firstRecoveredGallons = null
            if (old != null) return old
        }
        val start = started ?: return null
        if (done) return null
        if (now < last || now - last > 120_000L) return finish("sampling_gap")
        last = now
        running = running || runningConfirmed
        if (freshZero && !running) {
            done = true
            return Result("acc_rejected", 0L, 0.0, false, cumulativeGallons)
        }
        if (engineOff) return finish("engine_off")
        if (firstFuelAt == null && (cumulativeGallons != null || flowAvailable)) {
            firstFuelAt = now
            firstRecoveredGallons = cumulativeGallons
        }
        // Fuel may become available before the two fresh RPM samples confirm running.
        // Preserve the original gap endpoint, then wait for independent RPM evidence.
        if (running && firstFuelAt != null)
            return finish("fuel_available", firstRecoveredGallons)
        if (now - start >= MAX_DURATION_MS) return finish("duration_cap")
        return null
    }

    fun finish(reason: String, recoveredGallons: Double? = null): Result? {
        val start = started ?: return null
        if (done) return null
        done = true
        val duration = ((firstFuelAt ?: last) - start).coerceIn(0L, MAX_DURATION_MS)
        return Result(reason, duration, duration / 60_000.0 * GALLONS_PER_MINUTE,
            running, recoveredGallons)
    }
}
