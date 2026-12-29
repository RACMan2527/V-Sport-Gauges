package com.aatorque.prefs

import android.content.Context
import com.aatorque.datastore.UserPreference
import com.aatorque.datastore.MaxControl
import com.aatorque.stats.VirtualPid
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.PublicDocuments
import kotlinx.coroutines.CancellationException

/** Only this release and the owner's existing S10 dashboard are eligible. */
internal object AfrDashboardUpgrade {
    private const val KEY = "dashboard_one_afrc_33600"
    private const val FILE = "dashboards.pb"

    fun corrected(data: UserPreference): UserPreference {
        val screen = data.screensList.firstOrNull() ?: return data
        val bar = screen.horizontalGauge
        if (screen.title != "V-SPORT DISPLAY" || bar.pid != "torque_ff125d,0" ||
            screen.gaugesList.map { it.pid } != listOf("torque_e15b07,-2138499810",
                "torque_e1a236,1880094478","torque_221c1b,-318725782")) return data
        val afr = bar.toBuilder().setPid(VirtualPid.PREFIX + VirtualPid.AFR)
            .setDisabled(false).setLabel("AFRc").setShowLabel(true).clearUnit()
            .setEnableScript(false).clearCustomScript().clearAlarms().setWholeNumbers(false)
            .clearHorizontalMinValue().clearHorizontalMaxValue().setMinValue(8).setMaxValue(22)
            .setCenterZero(false).setCenterValue(14.7).setTicksActive(true)
            .setScaleTickCount(13).setScaleLabelCount(5)
            .setMaxMarksActive(MaxControl.BOTH).setMaxValuesActive(MaxControl.BOTH)
            .setHorizontalDailyMaxEnabled(true).setModifierEnabled(false).build()
        return data.toBuilder().setScreens(0,screen.toBuilder().setHorizontalGauge(afr)).build()
    }

    suspend fun runOnce(context: Context) {
        if (BuildConfig.VERSION_NAME != "3.36.0" || android.os.Build.MODEL != "SM-G975U1") return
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
            DiagnosticLog.event("AFRC_DASHBOARD_UPGRADE", if (pending) "corrected=true export=verified" else "no_match")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticLog.event("AFRC_DASHBOARD_UPGRADE", "retry=true error=${e.javaClass.simpleName}")
        }
    }
}
