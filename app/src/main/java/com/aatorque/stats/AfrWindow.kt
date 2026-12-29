package com.aatorque.stats

/** Downstream AFRc consumer. Neither timing nor validation feeds back to the reader. */
internal class AfrWindow {
    companion object {
        val process = AfrWindow()
        // Provisional gasoline AFRc envelope, independent of user-selected dial limits.
        fun eligible(value: Double) = value in 8.0..22.0
        private const val WINDOW = 3000L
    }

    private data class Point(val at: Long, val rate: Double)
    private val air = mutableListOf<Point>()
    private val fuel = mutableListOf<Point>()
    private var epoch = -1L
    private var lastFrame: ObdFrame? = null
    private var result: NativeSchedule.Sample? = null
    var comparison: Double? = null
        private set

    private fun clear() {
        air.clear()
        fuel.clear()
        comparison = null
        result = null
    }

    // Integrate piecewise-linear g/s on exactly the same time interval for both
    // streams. Interpolate both edges and never extrapolate past the earlier reply.
    private fun grams(series: MutableList<Point>, end: Long): Double? {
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
        val pair = NativeFeed.calculated(VirtualPid.AFR,frame,now)
        if (lastFrame === frame && pair != null) return result
        val previous = lastFrame
        val repeated = previous === frame
        lastFrame = frame
        val a = frame.extra["0110"]
        val b = frame.extra["22009D"]
        val ta = frame.sampledAt["0110"]
        val tb = frame.sampledAt["22009D"]
        if (pair == null || ta == null || tb == null || a == null || b == null ||
            a >= Float.MAX_VALUE.toDouble() || b >= Float.MAX_VALUE.toDouble()) {
            clear()
            if (!repeated && (ta != null || tb != null))
                log("airAt=$ta fuelAt=$tb maf=$a fuel=$b rpm=${frame.rpm} usable=false")
            return null
        }
        if (previous != null && (previous.sampledAt["0110"] == ta || previous.sampledAt["22009D"] == tb)) {
            if (previous.sampledAt["0110"] == ta && previous.sampledAt["22009D"] == tb) return result
            clear()
            return null
        }
        if (air.isNotEmpty()) {
            val da = ta-air.last().at
            val df = tb-fuel.last().at
            if (da <= 0L || df <= 0L) {
                clear()
                return null
            }
            if (da > 2000L || df > 2000L) clear()
        }
        air.add(Point(ta,a))
        fuel.add(Point(tb,b))
        val end = minOf(ta,tb)
        val airMass = grams(air,end)
        val fuelMass = grams(fuel,end)
        // Retain positive transient outliers in the comparison only. Never put
        // the experimental ratio into a gauge, modifier, alarm or peak store.
        comparison = if (airMass != null && fuelMass != null && fuelMass > 0.0)
            (airMass/fuelMass).takeIf { it.isFinite() } else null
        result = pair.takeIf { eligible(it.value) }
        log("airAt=$ta fuelAt=$tb deltaMs=${tb-ta} maf=$a fuel=$b raw=${pair.value} mass3s=$comparison usable=${result!=null}")
        return result
    }
}
