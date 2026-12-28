package com.aatorque.prefs

import android.content.Context
import com.aatorque.datastore.UserPreference
import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.PublicDocuments
import kotlinx.coroutines.CancellationException

/** 3.34.20: repair the exported horizontal US gallon conversion only. */
internal object FuelFlowUpgrade {
    private const val KEY = "horizontal_fuel_33420"
    private const val FILE = "dashboards.pb"
    private const val OLD = "ROUND(a*3.758411784,1)"
    private const val NEW = "ROUND(a / 3.785411784,1)"

    fun corrected(data: UserPreference): UserPreference {
        var result = data
        data.screensList.forEachIndexed { index, screen ->
            val bar = screen.horizontalGauge
            if (bar.pid.removePrefix("torque_").equals("ff125d,0", true) &&
                bar.enableScript && bar.unit.trim().lowercase() in setOf("g/h", "gal/h") &&
                bar.customScript.filterNot { it.isWhitespace() }.equals(OLD, true)) {
                val fixed = bar.toBuilder().setCustomScript(NEW).build()
                result = result.toBuilder().setScreens(index,
                    screen.toBuilder().setHorizontalGauge(fixed).build()).build()
            }
        }
        return result
    }

    suspend fun runOnce(context: Context) {
        val prefs = context.getSharedPreferences("dashboard_upgrades", Context.MODE_PRIVATE)
        if (prefs.getString(KEY, "") == "done") return
        try {
            // Persist intent before committing DataStore so process death cannot lose the export.
            context.dataStore.updateData { current ->
                val fixed = corrected(current)
                if (fixed !== current) check(prefs.edit().putString(KEY, "pending").commit())
                fixed
            }
            val pending = prefs.getString(KEY, "") == "pending"
            if (pending) {
                val bytes = DashboardExport.bytes(context)
                val uri = PublicDocuments.write(context, PublicDocuments.EXPORTS, FILE,
                    "application/octet-stream", bytes)
                check(context.contentResolver.openInputStream(uri)?.use {
                    it.readBytes().contentEquals(bytes)
                } == true)
            }
            check(prefs.edit().putString(KEY, "done").commit())
            DiagnosticLog.event("FUEL_FLOW_UPGRADE", if (pending) "corrected=true export=verified" else "no_match")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticLog.event("FUEL_FLOW_UPGRADE", "retry=true error=${e.javaClass.simpleName}")
        }
    }
}
