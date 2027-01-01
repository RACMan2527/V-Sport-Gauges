package com.aatorque.prefs

import android.content.Context
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.PublicDocuments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One release, one device, one verified export. The import hook also handles
 * KingInstaller reinstalls that start with default settings before restoration. */
internal object Trip3DashboardUpgrade {
    private const val KEY = "trip3_layout_34702"
    private const val FILE = "dashboards.pb"
    private val lock = Mutex()

    suspend fun runOnce(context: Context) {
        if (BuildConfig.VERSION_NAME != "3.47.2" || android.os.Build.MODEL != "SM-G975U1") return
        lock.withLock {
            val prefs = context.getSharedPreferences("dashboard_upgrades", Context.MODE_PRIVATE)
            try {
                val result = Trip3DashboardUpgradeFlow.run(
                    stage = { prefs.getString(KEY, "").orEmpty() },
                    saveStage = { check(prefs.edit().putString(KEY, it).commit()) },
                    update = { transform -> context.dataStore.updateData { transform(it) } },
                    export = {
                        val bytes = DashboardExport.bytes(context)
                        val uri = PublicDocuments.write(context, PublicDocuments.EXPORTS, FILE,
                            "application/octet-stream", bytes)
                        check(context.contentResolver.openInputStream(uri)?.use {
                            it.readBytes().contentEquals(bytes)
                        } == true)
                    }
                )
                when (result) {
                    Trip3DashboardUpgradeFlow.Result.ALREADY_DONE -> Unit
                    Trip3DashboardUpgradeFlow.Result.NO_MATCH ->
                        DiagnosticLog.event("TRIP3_DASHBOARD_UPGRADE", "waiting_for_matching_dashboard")
                    Trip3DashboardUpgradeFlow.Result.EXPORTED ->
                        DiagnosticLog.event("TRIP3_DASHBOARD_UPGRADE", "corrected=true export=verified")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLog.event("TRIP3_DASHBOARD_UPGRADE", "retry=true error=${e.javaClass.simpleName}")
            }
        }
    }
}
