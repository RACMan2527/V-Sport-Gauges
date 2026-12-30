package com.aatorque.stats

import android.content.Context
import android.content.Intent
import android.os.Build

/** Serialized, fail-closed shutdown barrier for Queen's package replacement. */
object QueenUpdateShutdown {
    @Volatile private var preparing = false

    fun isPreparing(): Boolean = preparing

    suspend fun prepare(context: Context): Boolean {
        check(!preparing) { "Queen shutdown already active" }
        if (TelemetryReadGate.paused) {
            DiagnosticLog.event("QUEEN_UPDATE", "stage=deferred_pid_recovery")
            return false
        }
        preparing = true
        DiagnosticLog.event("QUEEN_UPDATE", "stage=stop_polling")
        val owners = GaugeRefresher.pauseAllForQueenUpdate()
        DiagnosticLog.event("QUEEN_UPDATE", "pausedOwners=$owners")
        return true
    }

    fun restore(context: Context) {
        if (!preparing) return
        preparing = false
        GaugeRefresher.restoreAfterQueenCancel()
        DiagnosticLog.event("QUEEN_UPDATE", "stage=restore")
        try {
            val intent = Intent(context, BackgroundFuelService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        } catch (e: Exception) {
            DiagnosticLog.event("QUEEN_UPDATE", "stage=restore_error type=${e.javaClass.simpleName}")
        }
    }
}
