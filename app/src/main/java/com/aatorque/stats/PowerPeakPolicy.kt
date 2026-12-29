package com.aatorque.stats

internal object PowerPeakPolicy {
    const val PERCENT = 25
    fun applies(pid: String) = when (pid) {
        "torque_e15b07,-2138499810", "torque_e17181,-2138499810",
        "torque_e1a236,1880094478", "torque_e6d079,1880094478" -> true
        else -> false
    }

    fun confirmedValue(first: Double, second: Double, firstToken: Long, secondToken: Long, elapsedMs: Long): Double? {
        if (firstToken <= 0L || secondToken <= firstToken || elapsedMs !in 0L..2_000L) return null
        if (!first.isFinite() || !second.isFinite()) return null
        val margin = kotlin.math.abs(first) * (PERCENT / 100.0)
        return if (second >= first - margin && second <= first + margin) maxOf(first, second) else null
    }
}
