package com.aatorque.prefs

import android.content.Context
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.PublicDocuments
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.io.File

/** Only the 3.30.2 upgrade exports automatically. Retry failures on next launch. */
internal object DashboardUpgradeExport {
    fun start(context: Context, scope: CoroutineScope) {
        if (BuildConfig.VERSION_NAME != "3.30.2") return
        val marker = context.getSharedPreferences("dashboard_upgrade_export", Context.MODE_PRIVATE)
        if (marker.getBoolean("complete_3302", false)) return
        // Fresh install: do not export on a later launch after default settings are saved.
        if (!File(context.filesDir, "datastore/user_prefs.pb").isFile) {
            marker.edit().putBoolean("complete_3302", true).commit()
            return
        }
        scope.launch {
            try {
                val bytes = DashboardExport.bytes(context)
                val previous = if (PublicDocuments.hasFolderAccess(context))
                    PublicDocuments.readExisting(context, PublicDocuments.EXPORTS, "dashboards.pb") else null
                try {
                    val uri = PublicDocuments.write(context, PublicDocuments.EXPORTS,
                        "dashboards.pb", SettingsActivity.EXPORT_MIME, bytes)
                    val verified = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    check(verified != null && verified.contentEquals(bytes)) { "Dashboard export verification failed" }
                } catch (e: Exception) {
                    if (previous != null) try {
                        PublicDocuments.write(context, PublicDocuments.EXPORTS,
                            "dashboards.pb", SettingsActivity.EXPORT_MIME, previous)
                    } catch (restore: Exception) {
                        DiagnosticLog.event("DASHBOARD_UPGRADE_EXPORT", "restore_failed=${restore.message}")
                    }
                    throw e
                }
                check(marker.edit().putBoolean("complete_3302", true).commit())
                DiagnosticLog.event("DASHBOARD_UPGRADE_EXPORT", "version=3.30.2 success=true bytes=${bytes.size}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLog.event("DASHBOARD_UPGRADE_EXPORT", "version=3.30.2 success=false error=${e.message}")
            }
        }
    }
}
