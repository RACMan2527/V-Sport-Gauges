package com.aatorque.stats

import com.aatorque.datastore.Display

/** Scale choices belong to the individual dashboard Display, never global preferences. */
internal object GaugeScaleSettings {
    data class Counts(val ticks: Int, val labels: Int) {
        fun labelsFor(crossesZero: Boolean): Int =
            GaugeScale.compatibleLabels(ticks, labels, crossesZero)
    }

    fun normalize(ticks: Int, labels: Int, round: Boolean, crossesZero: Boolean = false): Counts {
        val validTicks = if (ticks in GaugeScale.tickCountsFor(crossesZero)) ticks else 11
        val requested = if (labels > 0) labels else if (round) 3 else 6
        if (crossesZero) {
            val validLabels = GaugeScale.crossingLabels(requested)
            return Counts(GaugeScale.crossingTicks(validTicks, validLabels), validLabels)
        }
        return Counts(validTicks, GaugeScale.compatibleLabels(validTicks, requested))
    }

    fun center(display: Display, round: Boolean): Double? {
        val lo = if (!round && display.hasHorizontalMinValue()) display.horizontalMinValue else display.minValue.toDouble()
        val hi = if (!round && display.hasHorizontalMaxValue()) display.horizontalMaxValue else display.maxValue.toDouble()
        return display.centerValue.takeIf { display.hasCenterValue() && minOf(lo,hi) < it && it < maxOf(lo,hi) }
    }

    fun read(display: Display, round: Boolean): Counts {
        val minimum = if (!round && display.hasHorizontalMinValue()) display.horizontalMinValue else display.minValue.toDouble()
        val maximum = if (!round && display.hasHorizontalMaxValue()) display.horizontalMaxValue else display.maxValue.toDouble()
        val crossesZero = center(display,round) != null || (!display.hasCenterZero() || display.centerZero) && minOf(minimum, maximum) < 0.0 && maxOf(minimum, maximum) > 0.0
        return normalize(display.scaleTickCount, display.scaleLabelCount, round, crossesZero)
    }
}
