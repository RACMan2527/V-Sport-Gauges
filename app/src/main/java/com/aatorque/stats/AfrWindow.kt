package com.aatorque.stats

/** Downstream AFRc consumer. Neither timing nor validation feeds back to the reader. */
internal class AfrWindow {
    companion object {
        val process = AfrWindow()
        // Provisional gasoline AFRc envelope, independent of user-selected dial limits.
        fun eligible(value: Double) = value in 8.0..22.0
        private const val WINDOW = 3000L
        private const val MAX_AGE = 2000L
    }

    private data class Point(val at: Long, val rate: Double)
    private val air = mutableListOf<Point>()
    private val fuel = mutableListOf<Point>()
    private var epoch = -1L
    private var lastFrame: ObdFrame? = null
    private var lastPairAir: Long? = null
    private var lastPairFuel: Long? = null
    private var result: NativeSchedule.Sample? = null
    var comparison: Double? = null
        private set

    private fun clear() {
        air.clear()
        fuel.clear()
        comparison = null
        result = null
        lastPairAir = null
        lastPairFuel = null
    }

    // Retention is display continuity only. The original physical timestamp
    // survives, so a held value cannot become a new modifier/peak sample.
    private fun held(now: Long): NativeSchedule.Sample? {
        result = result?.takeIf { now-it.at in 0L..MAX_AGE }
        return result
    }

    private fun fresh(at: Long?, now: Long) = at != null && now-at in 0L..MAX_AGE
    private fun positive(rate: Double?) = rate != null && rate.isFinite() &&
        rate > 0.0 && rate < Float.MAX_VALUE.toDouble()

    // Integrate piecewise-linear g/s on exactly the same time interval for both
    // streams. Interpolate both edges and never extrapolate past the earlier reply.
    private fun grams(series: MutableList<Point>, end: Long): Double? {
        if (series.isEmpty()) return null
        val start = end - WINDOW
        while (series.size > 1 && series[1].at <= start) series.removeAt(0)
        if (series.first().at > start || series.last().at < end) return null
        var sum = 0.0
        for (i in 1 until series.size) {
            val a = series[i-1]
            val b = series[i]
            val from = maxOf(a.at,start)
            val to = minOf(b.at,end)
            if (to <= from) continue
            fun rate(t: Long) = a.rate + (b.rate-a.rate)*(t-a.at)/(b.at-a.at)
            sum += (rate(from)+rate(to))*(to-from)/2000.0
        }
        return sum
    }

    @Synchronized
    fun observe(frame: ObdFrame?, now: Long, source: Long, log: (String) -> Unit): NativeSchedule.Sample? {
        if (source != epoch || frame == null) {
            clear()
            lastFrame = null
            epoch = source
        }
        if (frame == null) return null
        val repeated = lastFrame === frame
        lastFrame = frame
        val a = frame.extra["0110"]
        val b = frame.extra["22009D"]
        val ta = frame.sampledAt["0110"]
        val tb = frame.sampledAt["22009D"]

        // Genuine zero flow (fuel cut), invalid physical data, or a stopped
        // engine is not a finite AFR. Do not show a held result across these.
        if ((a != null && !positive(a)) || (b != null && !positive(b)) || frame.rpm == 0.0) {
            clear()
            if (!repeated && (ta != null || tb != null))
                log("airAt=$ta fuelAt=$tb maf=$a fuel=$b rpm=${frame.rpm} usable=false held=false reason=invalid_or_zero_input")
            return null
        }
        if (ta == null || tb == null || a == null || b == null || !fresh(ta,now) || !fresh(tb,now)) {
            // Incomplete coverage cannot contribute to the experimental mass
            // comparison. A still-fresh previously validated pair may be held.
            air.clear()
            fuel.clear()
            comparison = null
            val previous = held(now)
            if (!repeated && (ta != null || tb != null))
                log("airAt=$ta fuelAt=$tb maf=$a fuel=$b rpm=${frame.rpm} usable=false held=${previous!=null} reason=missing_or_expired_input")
            return previous
        }
        if (repeated) return held(now)

        // The two physical streams advance independently. A frame containing
        // only a new MAF or only new fuel mass is not a gap in either stream.
        fun discontinuity(series: List<Point>, at: Long): Boolean =
            series.lastOrNull()?.let { at < it.at || at-it.at > MAX_AGE } == true
        if (discontinuity(air,ta) || discontinuity(fuel,tb)) clear()
        if (air.lastOrNull()?.at != ta) air.add(Point(ta,a))
        if (fuel.lastOrNull()?.at != tb) fuel.add(Point(tb,b))
        val end = minOf(ta,tb)
        val airMass = grams(air,end)
        val fuelMass = grams(fuel,end)
        // This comparison remains diagnostic-only; no experimental ratio is
        // passed to a gauge, modifier, alarm or peak store.
        comparison = if (airMass != null && fuelMass != null && fuelMass > 0.0)
            (airMass/fuelMass).takeIf { it.isFinite() } else null

        val pair = NativeFeed.calculated(VirtualPid.AFR,frame,now)
        if (pair == null) {
            val previous = held(now)
            log("airAt=$ta fuelAt=$tb maf=$a fuel=$b rpm=${frame.rpm} usable=false held=${previous!=null} mass3s=$comparison reason=timestamp_skew")
            return previous
        }
        // Never publish a new AFR from one reused leg, even if its timestamp
        // is close enough. A held result keeps the same original sample token.
        if (lastPairAir == ta || lastPairFuel == tb) return held(now)
        lastPairAir = ta
        lastPairFuel = tb
        val valid = eligible(pair.value)
        if (valid) result = pair
        val displayed = held(now)
        log("airAt=$ta fuelAt=$tb deltaMs=${tb-ta} maf=$a fuel=$b raw=${pair.value} mass3s=$comparison usable=$valid held=${!valid && displayed!=null}")
        return displayed
    }
}
