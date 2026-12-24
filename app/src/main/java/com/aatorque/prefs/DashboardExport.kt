package com.aatorque.prefs

import android.content.Context
import com.aatorque.datastore.Display
import com.aatorque.stats.RoadDataSettings
import com.aatorque.stats.TorqueRefresher
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Shared snapshot for manual and one-time upgrade export. */
internal object DashboardExport {
    suspend fun bytes(context: Context): ByteArray {
        val data = context.dataStore.updateData { current ->
            if (current.horizontalBarDisplay.pid.isNotBlank()) current
            else {
                val legacyBarSettings = context.getSharedPreferences("horizontal_bar_settings", Context.MODE_PRIVATE)
                val pid = current.horizontalBarPid.ifBlank {
                    legacyBarSettings.getString("pid", "0104") ?: "0104"
                }.removePrefix("torque_").uppercase()
                val title = current.horizontalBarTitle.ifBlank {
                    legacyBarSettings.getString("title", "PID $pid") ?: "PID $pid"
                }
                val min = current.horizontalBarMin.toDoubleOrNull()
                    ?: legacyBarSettings.getString("min", "0")?.toDoubleOrNull() ?: 0.0
                val max = current.horizontalBarMax.toDoubleOrNull()
                    ?: legacyBarSettings.getString("max", "100")?.toDoubleOrNull() ?: 100.0
                current.toBuilder().setHorizontalBarDisplay(
                    Display.newBuilder().setPid("torque_$pid").setLabel(title)
                        .setShowLabel(false).setHorizontalMinValue(min)
                        .setHorizontalMaxValue(if (max > min) max else min + 100.0)
                        .setMinValue(min.toInt()).setMaxValue(max.toInt()).build()
                ).build()
            }
        }
        if (data.horizontalBarDisplay.pid.isBlank()) {
            throw IOException("Horizontal gauge PID is not saved. Select a PID before exporting.")
        }
        val pollingPrefs = context.getSharedPreferences(TorqueRefresher.PREFS_NAME, Context.MODE_PRIVATE)
        val pollingInterval = pollingPrefs.getLong(
            TorqueRefresher.KEY_INTERVAL_MS, TorqueRefresher.DEFAULT_SAMPLE_INTERVAL
        ).coerceIn(50L, 500L)
        val exportedData = data.toBuilder()
            .setPidPollingIntervalMs(pollingInterval.toInt())
            .setRoadDatabaseOptions(RoadDataSettings.exportOptions(context)).build()
        return ByteArrayOutputStream().use { buffer ->
            UserPreferenceSerializer.writeTo(exportedData, buffer)
            buffer.toByteArray()
        }
    }
}
