package com.aatorque.stats

/** Independent monotonic counter advance, with the existing rate allowance. */
internal object FuelIndependentDelta {
    fun advance(anchor: Double, value: Double, from: Long, to: Long,
                maxPerSecond: Double, slackSeconds: Double): Double? {
        if (!anchor.isFinite() || !value.isFinite() || value < anchor ||
            from <= 0L || to < from) return null
        val delta = value - anchor
        return delta.takeIf { it <= ((to - from) / 1000.0 + slackSeconds) * maxPerSecond }
    }
}
