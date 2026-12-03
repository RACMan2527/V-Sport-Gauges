package com.aatorque.stats

/** Pure scale geometry. Both endpoints count as ticks and labels. */
internal object GaugeScale {
    val tickCounts = listOf(5, 7, 9, 11, 13, 17, 21, 31)

    fun labelCounts(ticks: Int, crossesZero: Boolean = false): List<Int> {
        require(ticks >= 2)
        return (2..ticks).filter { (ticks - 1) % (it - 1) == 0 &&
            (!crossesZero || (ticks % 2 == 1 && it % 2 == 1)) }
    }

    fun labelIndices(ticks: Int, labels: Int, crossesZero: Boolean = false): List<Int> {
        require(labels in labelCounts(ticks, crossesZero))
        return (0 until ticks step ((ticks - 1) / (labels - 1))).toList()
    }

    fun fraction(value: Double, minimum: Double, maximum: Double): Double {
        require(minimum.isFinite() && maximum.isFinite() && minimum < maximum && value.isFinite())
        val v = value.coerceIn(minimum, maximum)
        return if (minimum < 0 && maximum > 0) {
            if (v <= 0) 0.5 * (v - minimum) / -minimum else 0.5 + 0.5 * v / maximum
        } else (v - minimum) / (maximum - minimum)
    }

    fun valueAt(fraction: Double, minimum: Double, maximum: Double): Double {
        require(minimum.isFinite() && maximum.isFinite() && minimum < maximum && fraction.isFinite())
        val f = fraction.coerceIn(0.0, 1.0)
        return if (minimum < 0 && maximum > 0) {
            if (f <= 0.5) minimum * (1 - 2 * f) else maximum * (2 * f - 1)
        } else minimum + (maximum - minimum) * f
    }
}
