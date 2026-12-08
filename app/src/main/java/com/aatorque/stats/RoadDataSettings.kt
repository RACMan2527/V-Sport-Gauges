package com.aatorque.stats

import android.content.Context
import com.aatorque.datastore.RoadDatabaseOptions

internal object RoadDataSettings {
    private const val PREFS = "road_data_settings"
    private val supportedStates = listOf("DE", "PA", "MD")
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

    /** Export current user choices, never database files, metadata or Android permissions. */
    fun exportOptions(context: Context): RoadDatabaseOptions {
        val local = prefs(context).all
        val builder = RoadDatabaseOptions.newBuilder()
        for (state in supportedStates) {
            builder.putEnabledStates(state, local["enabled_$state"] as? Boolean ?: (state == "DE"))
        }
        return builder.setAutomaticUpdates(local["auto"] as? Boolean ?: true)
            .setUpdateIntervalDays((local["interval_days"] as? Int ?: 7).coerceIn(1, 30))
            .build()
    }

    /** Only explicitly supplied settings are restored. Old exports leave local choices alone. */
    fun restoreOptions(context: Context, options: RoadDatabaseOptions) {
        val editor = prefs(context).edit()
        for (state in supportedStates) {
            options.enabledStatesMap[state]?.let { editor.putBoolean("enabled_$state", it) }
        }
        if (options.hasAutomaticUpdates()) editor.putBoolean("auto", options.automaticUpdates)
        if (options.hasUpdateIntervalDays() && options.updateIntervalDays in 1..30) {
            editor.putInt("interval_days", options.updateIntervalDays)
        }
        check(editor.commit()) { "Cannot restore Road Data settings" }
        DiagnosticLog.event("ROAD_DATABASE_OPTIONS_IMPORTED",
            "DE=${enabled(context, "DE")} PA=${enabled(context, "PA")} MD=${enabled(context, "MD")} auto=${auto(context)} intervalDays=${intervalDays(context)}")
    }

}
