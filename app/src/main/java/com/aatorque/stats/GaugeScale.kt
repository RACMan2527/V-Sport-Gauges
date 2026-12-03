package com.aatorque.stats

/** Pure scale geometry. Both endpoints count as ticks and labels. */
internal object GaugeScale {
    val tickCounts = listOf(5, 7, 9, 11, 13, 17, 21, 31)

    fun labelCounts(ticks: Int, crossesZero: Boolean = false): List<Int> {
        require(ticks >= 2)
        // Crossing scales need a physical midpoint tick and matching labels
        // on both sides. Labels need not have identical tick gaps when the
        // number of intervals per half is not evenly divisible.
        if (crossesZero) {
            require(ticks >= 3 && ticks % 2 == 1)
            return (3..ticks step 2).toList()
        }
        return (2..ticks).filter { (ticks - 1) % (it - 1) == 0 }
    }

    fun labelIndices(ticks: Int, labels: Int, crossesZero: Boolean = false): List<Int> {
        require(labels in labelCounts(ticks, crossesZero))
        if (!crossesZero)
            return (0 until ticks step ((ticks - 1) / (labels - 1))).toList()
        val middle = (ticks - 1) / 2
        val intervals = (labels - 1) / 2
        // Round to the nearest physical tick on one half, then mirror it.
        // Endpoints and the exact zero tick are always included.
        val left = (0..intervals).map { (it * middle + intervals / 2) / intervals }
        return left + left.dropLast(1).asReversed().map { ticks - 1 - it }
    }

    fun compatibleLabels(ticks: Int, requested: Int, crossesZero: Boolean = false): Int =
        labelCounts(ticks, crossesZero).minWithOrNull(
            compareBy<Int> { kotlin.math.abs(it.toLong() - requested) }
                .thenBy { if (crossesZero) -it else it }
        ) ?: error("No compatible scale labels")

    /** Use whole numbers normally; add only the precision necessary for small
     *  intervals or fractional endpoints. Formatting never changes geometry. */
    fun labelPrecision(minimum: Double, maximum: Double, labels: Int, ticks: Int? = null): Int {
        val crossesZero = minimum < 0.0 && maximum > 0.0
        val step = if (crossesZero && ticks != null) {
            val indices = labelIndices(ticks, labels, true)
            val smallestGap = indices.zipWithNext().minOf { (a, b) -> b - a }
            minOf(-minimum, maximum) * smallestGap / ((ticks - 1) / 2.0)
        } else if (crossesZero)
            minOf(-minimum, maximum) / ((labels - 1) / 2.0)
        else (maximum - minimum) / (labels - 1)
        var precision = 0
        while (precision < 6 && step * Math.pow(10.0, precision.toDouble()) < 1.0 - 1e-9) precision++
        // Fractional configured endpoints should not be misleadingly rounded away.
        for (endpoint in listOf(minimum, maximum)) {
            var digits = 0
            while (digits < 6) {
                val scaled = endpoint * Math.pow(10.0, digits.toDouble())
                if (kotlin.math.abs(scaled - kotlin.math.round(scaled)) <= 1e-5 * maxOf(1.0, kotlin.math.abs(scaled))) break
                digits++
            }
            precision = maxOf(precision, digits)
        }
        return precision
    }

    fun formatLabel(value: Double, locale: java.util.Locale, precision: Int): String {
        val digits = precision.coerceIn(0, 6)
        val format = java.text.DecimalFormat(
            if (digits == 0) "0" else "0." + "#".repeat(digits),
            java.text.DecimalFormatSymbols.getInstance(locale)
        )
        format.roundingMode = java.math.RoundingMode.HALF_UP
        val halfUnit = 0.5 / Math.pow(10.0, digits.toDouble())
        return format.format(if (kotlin.math.abs(value) < halfUnit) 0.0 else value)
    }

    // Retain the native range for the library, but remap asymmetric crossing
    // values so that zero corresponds to its angular midpoint.
    fun positionValue(value: Float, minimum: Float, maximum: Float): Float =
        if (value.isFinite() && minimum < 0f && maximum > 0f)
            (minimum + fraction(value.toDouble(), minimum.toDouble(), maximum.toDouble()) * (maximum - minimum)).toFloat()
        else value

    fun actualValue(position: Float, minimum: Float, maximum: Float): Float =
        if (position.isFinite() && minimum < 0f && maximum > 0f)
            valueAt((position.toDouble() - minimum) / (maximum - minimum), minimum.toDouble(), maximum.toDouble()).toFloat()
        else position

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
