package com.aatorque.stats

/** A physical observation cannot carry derived, corrected or integrated values. */
internal data class PhysicalFrame(
    val rpm: Double?, val kph: Double?, val seconds: Double? = null, val load: Double? = null,
    val extra: Map<String,Double> = emptyMap(),
    val enhanced: Map<String,Double> = emptyMap(),
    val sampledAt: Map<String,Long> = emptyMap(),
    val sessionAt: Map<String,Long> = emptyMap(),
    val group: PhysicalGroup? = null,
    val fuel: FuelInputs? = null
)

internal data class PhysicalGroup(
    val plan: CalculationPlan, val samples: Map<NativeObd.Pid,Double>,
    val durationMs: Long, val oldestAt: Long
)

internal data class FuelInputs(
    val direct: NativeSchedule.Sample?, val maf: NativeSchedule.Sample?,
    val gm: Boolean, val at: Long, val missing: String? = null, val test: Boolean = false
)
