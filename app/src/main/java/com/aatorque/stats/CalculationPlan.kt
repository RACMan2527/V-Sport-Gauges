package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid
import com.aatorque.stats.UniversalPidCatalog.Kind

/** Resolve the graph once per dashboard change. Only the session cache survives a frame. */
internal class CalculationPlan(val catalog: UniversalPidCatalog, selections: List<String>) {
    private val ordered = catalog.ordered(selections)
    private val inputs = ordered.filter { it.kind == Kind.STANDARD }
        .associateWith { signal -> requireNotNull(Pid.from(signal)) }
    val signals = catalog.signals.mapNotNull { signal ->
        Pid.from(signal)?.let { it to signal }
    }.toMap()
    val requests = inputs.values.toSet()
    private val derived = ordered.filter { it.kind == Kind.CALCULATED }
    private val dependencies = derived.flatMap { it.dependencies.values }.toSet()
    val session = inputs.filterKeys { it.priority == UniversalPidCatalog.Priority.SESSION }.values.toSet()
    val group = inputs.filterKeys { it.id in dependencies }.values.toSet() - session
    val remaining = requests - session - group

    fun evaluate(raw: Map<Pid,Double>, elapsed: Long): Map<String,Double> {
        if (derived.isEmpty() || elapsed !in 0L..500L) return emptyMap()
        val values = mutableMapOf<String,Double>()
        for ((signal,pid) in inputs) {
            val v = raw[pid] ?: continue
            if (v.isFinite() && v in requireNotNull(signal.min)..requireNotNull(signal.max))
                values[signal.id] = v
        }
        val results = mutableMapOf<String,Double>()
        for (signal in derived) {
            val args = DoubleArray(signal.dependencies.size)
            var count = 0
            for (id in signal.dependencies.values) {
                val v = values[id] ?: break
                if (signal.id == "engine.crank_torque" && id == "engine.rpm" && v !in 301.0..7000.0) break
                args[count++] = v
            }
            if (count != args.size) continue
            val result = signal.calculation?.calculate(args) ?: continue
            if (result < (signal.min ?: -Double.MAX_VALUE) || result > (signal.max ?: Double.MAX_VALUE)) continue
            values[signal.id] = result
            results[signal.id] = result
        }
        return results
    }
}
