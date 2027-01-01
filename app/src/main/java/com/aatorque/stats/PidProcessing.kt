package com.aatorque.stats

internal data class ObdFrame(val rpm: Double?, val kph: Double?, val seconds: Double? = null,
    val load: Double? = null, val torque: Double? = null, val hp: Double? = null,
    val extra: Map<String,Double> = emptyMap(),
    val enhanced: Map<String,Double> = emptyMap(),
    val sampledAt: Map<String,Long> = emptyMap(),
    val sessionAt: Map<String,Long> = emptyMap(),
    val trip: Map<String,Double> = emptyMap(),
    val fuelRate: NativeFuelRate.Sample? = null,
    val fuelGapCause: String? = null,
    val ecuFuelRate: NativeFuelRate.Sample? = null,
    val mafFuelRate: NativeFuelRate.Sample? = null)

/** One processor per connection. Never use worker time as a physical sample token. */
internal class PidProcessing {
    private val selector = NativeFuelRate.Selector()
    private var lastGroup: PhysicalGroup? = null
    private var lastValues = emptyMap<String,Double>()

    private fun FuelInputs.directRate() = direct?.let {
        NativeFuelRate.direct(it.value,it.at,if (gm) NativeFuelRate.Source.DIRECT_22005E
            else NativeFuelRate.Source.DIRECT_015E)
    }?.takeIf { it.fresh(at) }

    private fun FuelInputs.estimate() = maf?.let {
        NativeFuelRate.estimate(it.value,it.at)
    }?.takeIf { it.fresh(at) }

    fun preview(inputs: FuelInputs, rpm: Double?) {
        if (running(rpm)) AcquisitionStatus.preview =
            AcquisitionStatus.FuelInputs(inputs.directRate(), inputs.estimate())
    }

    fun process(raw: PhysicalFrame): ObdFrame {
        val group = raw.group
        // Early and full publications share the same immutable group.
        if (group != null && group !== lastGroup) {
            lastValues = group.plan.evaluate(group.samples,group.durationMs)
            lastGroup = group
        }
        val derived = if (group == null) emptyMap() else lastValues
        val stamps = if (group == null || derived.isEmpty()) raw.sampledAt
            else raw.sampledAt + derived.keys.associateWith { group.oldestAt }
        val fuel = raw.fuel
        val active = if (fuel?.test == true) (raw.rpm ?: 0.0) > 300.0 else running(raw.rpm)
        val direct = fuel?.directRate()
        val estimate = if (active) fuel?.estimate() else null
        val selected = fuel?.let { selector.select(direct,estimate,it.at) }
        return ObdFrame(raw.rpm,raw.kph,raw.seconds,raw.load,
            derived["engine.crank_torque"],derived["engine.crank_horsepower"],
            if (derived.isEmpty()) raw.extra else raw.extra + derived,
            raw.enhanced,stamps,raw.sessionAt,fuelRate=selected,
            fuelGapCause=if (active && selected==null) fuel?.missing else null,
            ecuFuelRate=direct,mafFuelRate=estimate)
    }

    companion object {
        fun running(rpm: Double?) = (rpm ?: 0.0) in 301.0..7000.0
    }
}
