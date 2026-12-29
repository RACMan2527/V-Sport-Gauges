package com.aatorque.stats

/**
 * Startup-only estimate; FuelTracker owns qualification and reconciliation.
 * Never assumes charging means running. A recovered cumulative counter is
 * reported, not blindly subtracted: its coverage of the missing interval
 * is not established by the Torque API.
 */
internal class RemoteStartFuelEstimate {
    companion object {
        const val GALLONS_PER_MINUTE = 0.014
        const val MAX_DURATION_MS = 900_000L

        // Propulsion at first contact can be normal Android Auto / adapter startup latency.
        // Use pre-connection runtime only. Waiting for the first fuel reading adds no evidence.
        fun permitsStartup(firstMode: Int?, beforeConnectionMs: Long?): Boolean =
            firstMode != 4 || (beforeConnectionMs != null && beforeConnectionMs >= 60_000L)

        // Runtime is evidence of a missed stationary startup, not proof of the key mode.
        // Require a material lead over ECU connection or first confirmed RPM after UNKNOWN.
        fun fromRuntime(startWall: Long, epoch: Long, fuelToken: Long, firstRunningWall: Long,
                        unknownSeen: Boolean, running: Boolean, increasing: Boolean,
                        stationary: Boolean, recovered: Double?): Result? {
            if (epoch <= 0L || startWall <= 0L || fuelToken < epoch || !stationary ||
                !increasing || !(running || unknownSeen)) return null
            val gap = fuelToken - startWall
            val lead = epoch - startWall
            val rpmLead = if (unknownSeen && firstRunningWall > 0L) firstRunningWall - startWall else 0L
            if (gap !in EngineRuntimeEvidence.SIGNIFICANT_MS..MAX_DURATION_MS ||
                lead > MAX_DURATION_MS || startWall > epoch + 2_000L ||
                maxOf(lead, rpmLead, if (unknownSeen && increasing) gap else 0L) < EngineRuntimeEvidence.SIGNIFICANT_MS) return null
            return Result("runtime_confirmed", gap, gap / 60_000.0 * GALLONS_PER_MINUTE, true, recovered, epoch)
        }
    }
    data class Result(val reason: String, val durationMs: Long, val gallons: Double,
                      val runningConfirmed: Boolean, val recoveredGallons: Double?, val connectionEpoch: Long = 0L)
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
            return Result("acc_rejected", 0L, 0.0, false, cumulativeGallons, session)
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
            running, recoveredGallons, session)
    }
}

/** Freeze the motion evidence at the first usable fuel token. Later driving
 * must not invalidate a stationary startup; earlier observed movement must. */
internal class RemoteStartStartupMotion {
    enum class Motion { UNKNOWN, STATIONARY, MOVING }
    var motion = Motion.UNKNOWN
        private set
    fun permits(lead: Long, running: Boolean): Boolean = captured && when (motion) {
        Motion.STATIONARY -> true
        Motion.MOVING -> false
        Motion.UNKNOWN -> running && lead in 60000L..RemoteStartFuelEstimate.MAX_DURATION_MS
    }
    companion object {
        // Torque may report sub-meter trip drift while parked.
        fun meaningfulDistance(miles: Double) = miles > 0.001
        fun resume(savedStart: Long, currentStart: Long, fuel: Long, now: Long, lastApplied: Long) =
            savedStart > 0L && currentStart > lastApplied + 5000L &&
            kotlin.math.abs(savedStart - currentStart) <= 5000L && fuel >= savedStart &&
            now - fuel in 0L..120000L
    }
    private var moved = false
    private var captured = false
    var stationaryAtFuel = false
        private set

    fun reset() {
        motion = Motion.UNKNOWN
        moved = false
        captured = false
        stationaryAtFuel = false
    }

    fun observe(stationary: Boolean, moving: Boolean, firstFuel: Boolean) {
        if (captured) return
        moved = moved || moving
        if (firstFuel) {
            motion = when {
                moved -> Motion.MOVING
                stationary -> Motion.STATIONARY
                else -> Motion.UNKNOWN
            }
            stationaryAtFuel = stationary && !moved
            captured = true
        }
    }
}
