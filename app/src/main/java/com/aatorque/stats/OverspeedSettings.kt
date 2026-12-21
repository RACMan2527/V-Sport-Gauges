package com.aatorque.stats

import android.content.Context
import org.json.JSONObject

internal data class OverspeedSettings(
    val displayLimit: Boolean = true,
    val notification: Boolean = true,
    val amount: Int = 5,
    val displayMode: OverspeedDisplayMode = OverspeedDisplayMode.ON,
    val tone: OverspeedTone = OverspeedTone.ASCENDING,
    val volume: Int = 60,
    val assumedLimitEnabled: Boolean = true
) {
    fun toJson() = JSONObject()
        .put("displayLimit", displayLimit)
        .put("notification", notification)
        .put("amount", amount)
        .put("displayMode", displayMode.name)
        .put("tone", tone.name)
        .put("volume", volume)
        .put("assumedLimitEnabled", assumedLimitEnabled)

    companion object {
        private const val PREFS = "overspeed_settings"
        fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        private fun mode(value: String?) = OverspeedDisplayMode.values().firstOrNull { it.name == value } ?: OverspeedDisplayMode.ON
        private fun sound(value: String?) = OverspeedTone.values().firstOrNull { it.name == value } ?: OverspeedTone.ASCENDING

        fun read(context: Context): OverspeedSettings {
            val values = prefs(context).all
            return OverspeedSettings(
                values["displayLimit"] as? Boolean ?: true,
                values["notification"] as? Boolean ?: true,
                (values["amount"] as? Int ?: 5).coerceIn(1, 20),
                mode(values["displayMode"] as? String),
                sound(values["tone"] as? String),
                (values["volume"] as? Int ?: 60).coerceIn(0, 100),
                values["assumedLimitEnabled"] as? Boolean ?: true
            )
        }

        fun save(context: Context, value: OverspeedSettings) {
            write(context, value, false)
            AppStateStore.changed(context.applicationContext)
        }

        private fun write(context: Context, value: OverspeedSettings, restoring: Boolean) {
            val editor = prefs(context).edit()
                .putBoolean("displayLimit", value.displayLimit)
                .putBoolean("notification", value.notification)
                .putInt("amount", value.amount.coerceIn(1, 20))
                .putString("displayMode", value.displayMode.name)
                .putString("tone", value.tone.name)
                .putInt("volume", value.volume.coerceIn(0, 100))
                .putBoolean("assumedLimitEnabled", value.assumedLimitEnabled)
            if (restoring) check(editor.commit()) { "Cannot restore speed limit settings" }
            else editor.apply()
        }

        fun restore(context: Context, json: JSONObject) {
            val current = read(context)
            write(context, current.copy(
                displayLimit = json.opt("displayLimit") as? Boolean ?: current.displayLimit,
                notification = json.opt("notification") as? Boolean ?: current.notification,
                amount = (json.opt("amount") as? Number)?.toInt()?.takeIf { it in 1..20 } ?: current.amount,
                displayMode = OverspeedDisplayMode.values().firstOrNull { it.name == json.optString("displayMode") } ?: current.displayMode,
                tone = OverspeedTone.values().firstOrNull { it.name == json.optString("tone") } ?: current.tone,
                volume = (json.opt("volume") as? Number)?.toInt()?.takeIf { it in 0..100 } ?: current.volume,
                assumedLimitEnabled = json.opt("assumedLimitEnabled") as? Boolean ?: current.assumedLimitEnabled
            ), true)
        }
    }
}
