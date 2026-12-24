package com.aatorque.stats

/** Display-only, never used for data validation, records, alarms, or statistical history. */
internal object ViewRange {
    fun bound(value: Double, minimum: Int, maximum: Int): Double =
        if (value.isFinite() && minimum < maximum) value.coerceIn(minimum.toDouble(), maximum.toDouble()) else value
}
