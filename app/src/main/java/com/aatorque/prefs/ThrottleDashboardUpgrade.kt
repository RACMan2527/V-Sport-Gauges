package com.aatorque.prefs

import android.content.Context
import com.aatorque.datastore.UserPreference
import com.aatorque.datastore.MaxControl
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.PublicDocuments
import kotlinx.coroutines.CancellationException

/** Only this release and the owner's existing S10 dashboard are eligible. */
internal object ThrottleDashboardUpgrade {
    private const val KEY = "dashboard_one_throttle_34600"
    private const val FILE = "dashboards.pb"

    fun corrected(data: UserPreference): UserPreference {
        val screen = data.screensList.firstOrNull() ?: return data
        val bar = screen.horizontalGauge
        if (bar.pid == "torque_11,0" && bar.label=="THROTTLE") return data
        val throttle = bar.toBuilder().setPid("torque_11,0")
            .setDisabled(false).setLabel("THROTTLE").setShowLabel(true).setUnit("%")
            .setEnableScript(false).clearCustomScript().clearAlarms().setWholeNumbers(true)
            .clearHorizontalMinValue().clearHorizontalMaxValue().setMinValue(0).setMaxValue(100)
            .clearCenterValue().setCenterZero(false).setTicksActive(true)
            .setScaleTickCount(20).setScaleLabelCount(5)
            .setMaxMarksActive(MaxControl.OFF).setMaxValuesActive(MaxControl.OFF)
            .setHorizontalDailyMaxEnabled(false).setAllTimePeakActive(false).setModifierEnabled(false).build()
        return data.toBuilder().setScreens(0,screen.toBuilder().setHorizontalGauge(throttle)).build()
    }

    suspend fun runOnce(context: Context) {
        if (BuildConfig.VERSION_NAME != "3.46.0" || android.os.Build.MODEL != "SM-G975U1") return
        val prefs = context.getSharedPreferences("dashboard_upgrades", Context.MODE_PRIVATE)
        if (prefs.getString(KEY, "") == "done") return
        try {
            // Persist intent before committing DataStore so process death cannot lose the export.
            if (prefs.getString(KEY, "") != "export") context.dataStore.updateData { current ->
                val fixed = corrected(current)
                if (fixed !== current) check(prefs.edit().putString(KEY, "pending").commit())
                fixed
            }
            val pending = prefs.getString(KEY, "") in setOf("pending", "export")
            if (pending) {
                check(prefs.edit().putString(KEY, "export").commit())
                val bytes = DashboardExport.bytes(context)
                val uri = PublicDocuments.write(context, PublicDocuments.EXPORTS, FILE,
                    "application/octet-stream", bytes)
                check(context.contentResolver.openInputStream(uri)?.use {
                    it.readBytes().contentEquals(bytes)
                } == true)
            }
            check(prefs.edit().putString(KEY, "done").commit())
            DiagnosticLog.event("THROTTLE_DASHBOARD_UPGRADE", if (pending) "corrected=true export=verified" else "no_match")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticLog.event("THROTTLE_DASHBOARD_UPGRADE", "retry=true error=${e.javaClass.simpleName}")
        }
    }
}
