package com.aatorque.stats

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.delay

/** Serialized, fail-closed shutdown barrier for Queen's package replacement. */
object QueenUpdateShutdown {
    @Volatile private var preparing = false
    @Volatile private var backgroundGone = false
    private var previousBindings: List<TelemetryService> = emptyList()
    internal fun torqueSelected(context: Context): Boolean {
        return false
    }

    fun isPreparing(): Boolean = preparing
    fun backgroundDestroyed() { backgroundGone = true }

    suspend fun prepare(context: Context): Boolean {
        check(!preparing) { "Queen shutdown already active" }
        if (TorqueRecoveryGate.paused) {
            DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN", "stage=deferred_pid_recovery")
            return false
        }
        preparing = true
        backgroundGone = false
        DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN", "stage=stop_polling")
        val owners = GaugeRefresher.pauseAllForQueenUpdate()
        backgroundGone = true
        DiagnosticLog.event("QUEEN_UPDATE", "pausedOwners=$owners")
        return true
    }

    fun restore(context: Context) {
        if (!preparing) return
        preparing = false
        TelemetryService.restoreAfterQueenCancel(previousBindings)
        PidCatalogService.restoreAfterQueenCancel()
        GaugeRefresher.restoreAfterQueenCancel()
        previousBindings = emptyList()
        DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN", "stage=restore")
        try {
            val intent = Intent(context, BackgroundFuelService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        } catch (e: Exception) {
            DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN", "stage=restore_error type=${e.javaClass.simpleName}")
        }
    }
}
