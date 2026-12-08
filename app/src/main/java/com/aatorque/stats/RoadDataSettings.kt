package com.aatorque.stats

import android.content.Context

internal object RoadDataSettings {
    private const val PREFS = "road_data_settings"
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun enabled(context: Context, state: String): Boolean = prefs(context).getBoolean("enabled_$state", state == "DE")
    fun setEnabled(context: Context, state: String, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled_$state", enabled).apply()
    }
    fun auto(context: Context): Boolean = prefs(context).getBoolean("auto", true)
    fun setAuto(context: Context, enabled: Boolean) { prefs(context).edit().putBoolean("auto", enabled).apply() }
    fun intervalDays(context: Context): Int = prefs(context).getInt("interval_days", 7).coerceIn(1, 30)
    fun setIntervalDays(context: Context, days: Int) {
        prefs(context).edit().putInt("interval_days", days.coerceIn(1, 30)).apply()
    }
}
