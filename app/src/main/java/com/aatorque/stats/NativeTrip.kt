package com.aatorque.stats

/** One Native Drive selection, including automatic reconnects. No Torque counter baselines. */
internal class NativeTrip(private val accounting: NativeAccounting? = null,
    private val reportGap: (String) -> Unit = {}) {
    companion object {
        const val rateId = "fuel.engine_rate"
        const val rollingId = "native.rolling_mpg"
        val outputs = setOf("trip.distance","trip.time","trip.fuel","trip.mpg","fuel.flow","fuel.instant_mpg")
        private const val MPG = 3.785411784 / 1.609344
    }

    private data class Point(val at: Long, val value: Double, val km: Double)
    private var speed: Point? = null
    private var rate: Point? = null
    private var km = 0.0
    private var ms = 0L
    private var liters = 0.0
    private var coveredKm = 0.0
    private var coveredMs = 0L
    private val rolling = RollingMpg()
    private var gapAt: Long? = null
    private var gapCause: String? = null
    private var gaps = 0L
    val gapCount get() = gaps
    private var gapMs = 0L
    val summary get() = "km=$km ms=$ms liters=$liters coveredMs=$coveredMs coveredKm=$coveredKm fuelGaps=$gaps closedGapMs=$gapMs openGapCause=$gapCause"

    private fun openGap(now: Long, cause: String) {
        if (gapAt == null) {
            gapAt = now; gaps++
            gapCause = cause
            reportGap("state=started at=$now cause=$cause")
        } else if (gapCause != cause) {
            gapCause = cause
            reportGap("state=cause_changed at=$now cause=$cause")
        }
    }
    private fun closeGap(now: Long, reason: String) {
        val at = gapAt ?: return
        val duration = (now-at).coerceAtLeast(0L)
        gapMs += duration
        reportGap("state=ended at=$now durationMs=$duration cause=$gapCause reason=$reason")
        gapAt = null; gapCause = null
    }
    fun acquisitionGap(now: Long, cause: String) {
        // Only an established running/distance stream can start an acquisition gap.
        if (speed != null || rate != null || gapAt != null) openGap(rate?.at ?: speed?.at ?: now,cause)
        gap()
    }

    fun parked(now: Long) {
        closeGap(now,"engine_stopped")
        gap()
    }

    fun gap() {
        accounting?.gap()
        speed = null
        rate = null
        rolling.clear()
    }

    fun observe(frame: ObdFrame, now: Long, command: String?): ObdFrame {
        val kph = frame.kph
        if (kph == null || kph !in 0.0..255.0 || (frame.rpm ?: 0.0) !in 301.0..7000.0) {
            if (frame.rpm == 0.0) closeGap(now,"engine_stopped")
            else if (speed != null || rate != null) openGap(rate?.at ?: speed?.at ?: now,
                if (kph == null) "speed_unavailable" else "rpm_unavailable")
            gap()
            // Only deliver the independent live rate. Keep trip integration suspended.
            val live = frame.fuelRate ?: return frame
            if (!live.fresh(now) || live.litersPerHour !in 0.0..NativeFuelRate.MAX) return frame
            return frame.copy(trip=mapOf("fuel.flow" to live.litersPerHour),
                sampledAt=frame.sampledAt + ("fuel.flow" to live.calculatedAt))
        }
        val prior = speed
        if (prior != null) {
            val dt = now - prior.at
            if (dt !in 1L..2000L) {
                openGap(rate?.at ?: prior.at,"frame_interval")
                gap()
            } else {
                val increment = (kph + prior.value) * 0.5 * dt / 3600000.0
                km += increment
                ms += dt
            }
        }
        speed = Point(now,kph,km)
        val out = mutableMapOf("trip.distance" to km,"trip.time" to ms/1000.0)
        val sample = frame.fuelRate ?: NativeFuelRate.direct(
            command?.let { frame.extra[it] },command?.let { frame.sampledAt[it] })
        val at = sample?.at
        val flow = sample?.litersPerHour
        if (flow == null || flow !in 0.0..302.83294272 || at == null || now-at !in 0L..2000L) {
            openGap(rate?.at ?: now, frame.fuelGapCause ?: "fuel_sample_unavailable")
            accounting?.observe(NativeAccounting.Counters(now,km,ms/1000.0),null)
            rate = null
            rolling.clear()
            return frame.copy(trip=out)
        }
        // Blending/failover is one continuous effective rate. Only a genuine
        // missing or expired sample/interval resets integration qualification.
        val prev = rate
        if (prev == null || at != prev.at) {
            if (prev != null && at-prev.at in 1L..2000L) {
                val dt = at-prev.at
                liters += (flow + prev.value) * 0.5 * dt / 3600000.0
                coveredKm += km-prev.km
                coveredMs += dt
                closeGap(prev.at,"integration_resumed")
            } else {
                if (prev != null) openGap(prev.at,"fuel_sample_interval")
                rolling.clear()
            }
            rate = Point(at,flow,km)
            rolling.observe(at,coveredKm/1.609344,true,liters/3.785411784,kph == 0.0)
        }
        out["fuel.flow"] = flow
        if (kph == 0.0) out["fuel.instant_mpg"] = 0.0
        else if (flow > 0.0) {
            // Bound only the instantaneous display. Tiny positive flow can
            // otherwise produce thousands of MPG and invalidate the gauge.
            out["fuel.instant_mpg"] = (kph * MPG / flow).coerceAtMost(99.0)
        }
        if (coveredMs > 0) out["trip.fuel"] = liters
        if (liters > 0.0) out["trip.mpg"] = coveredKm * MPG / liters
        accounting?.observe(NativeAccounting.Counters(now,km,ms/1000.0,liters,
            out["trip.mpg"],coveredKm,at),flow)
        rolling.value(now)?.let { out[rollingId] = it }
        return frame.copy(trip=out,sampledAt=frame.sampledAt + ("fuel.flow" to requireNotNull(sample).calculatedAt))
    }
}
