package com.aatorque.stats

/** Independent, time-weighted engine-session averages. No coverage is invented
 * during an outage, stopped engine, or repeated cached sample. */
internal class NativeFuelAverages {
    data class Average(val litersPerHour: Double?, val coveredMs: Long) {
        val gallonsPerHour get() = litersPerHour?.div(3.785411784)
    }
    data class Snapshot(val ecu: Average, val maf: Average)

    private class Accumulator(private val method: NativeFuelRate.Source) {
        private var prior: NativeFuelRate.Sample? = null
        private var rateMillis = 0.0
        private var coveredMs = 0L
        fun observe(sample: NativeFuelRate.Sample?, now: Long) {
            val next = sample?.takeIf { (if (NativeFuelRate.isDirect(method)) NativeFuelRate.isDirect(it.source) else it.source == method) && it.fresh(now) &&
                it.litersPerHour in 0.0..NativeFuelRate.MAX }
            if (next == null) { breakCoverage(); return }
            val old = prior
            if (old != null && next.at <= old.at) return
            if (old != null && next.at-old.at in 1L..2000L) {
                val dt = next.at-old.at
                rateMillis += (old.litersPerHour+next.litersPerHour)*0.5*dt
                coveredMs += dt
            }
            prior = next
        }
        fun breakCoverage() { prior = null }
        fun reset() { breakCoverage(); rateMillis = 0.0; coveredMs = 0L }
        fun snapshot() = Average(if (coveredMs > 0) rateMillis/coveredMs else null,coveredMs)
    }
    private val comparison = NativeFuelComparison()
    private val ecu = Accumulator(NativeFuelRate.Source.DIRECT_015E)
    private val maf = Accumulator(NativeFuelRate.Source.ESTIMATED_MAF_0110)
    @Synchronized fun observe(direct: NativeFuelRate.Sample?, estimated: NativeFuelRate.Sample?, now: Long) {
        ecu.observe(direct,now); maf.observe(estimated,now)
        comparison.observe(direct,estimated,now)
    }
    @Synchronized fun breakCoverage() { ecu.breakCoverage(); maf.breakCoverage(); comparison.clear() }
    @Synchronized fun reset() { ecu.reset(); maf.reset(); comparison.clear() }
    @Synchronized fun comparisonValue(id: String, now: Long): Double? {
        val reading = comparison.snapshot(now) ?: return null
        return when (id) {
            VirtualPid.FUEL_FLOW_AVG -> reading.average
            VirtualPid.FUEL_FLOW_DELTA -> reading.delta
            else -> null
        }
    }
    @Synchronized fun snapshot() = Snapshot(ecu.snapshot(),maf.snapshot())
    companion object { val process = NativeFuelAverages() }
}
