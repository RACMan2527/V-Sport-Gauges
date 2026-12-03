package com.aatorque.stats

import android.content.Context

internal object GaugeScaleSettings {
    data class Counts(val ticks: Int, val labels: Int) {
        fun labelsFor(crossesZero: Boolean): Int =
            GaugeScale.compatibleLabels(ticks, labels, crossesZero)
    }

    fun read(context: Context, round: Boolean): Counts {
        val prefs = context.getSharedPreferences("gauge_typography", Context.MODE_PRIVATE)
        val prefix = if (round) "round" else "horizontal"
        val requested = prefs.getInt(prefix + "_tick_count", 11)
        val ticks = if (requested in GaugeScale.tickCounts) requested else 11
        return Counts(ticks, GaugeScale.compatibleLabels(ticks, prefs.getInt(prefix + "_label_count", if (round) 3 else 6)))
    }

    fun save(context: Context, round: Boolean, ticks: Int, labels: Int) {
        require(ticks in GaugeScale.tickCounts)
        val prefix = if (round) "round" else "horizontal"
        context.getSharedPreferences("gauge_typography", Context.MODE_PRIVATE).edit()
            .putInt(prefix + "_tick_count", ticks)
            .putInt(prefix + "_label_count", GaugeScale.compatibleLabels(ticks, labels))
            .apply()
        AppStateStore.changed(context)
    }
}
