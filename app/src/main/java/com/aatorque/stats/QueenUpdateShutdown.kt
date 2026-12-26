package com.aatorque.stats

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.delay

/** Serialized, fail-closed shutdown barrier for Queen's package replacement. */
object QueenUpdateShutdown {
    @Volatile private var preparing = false
    @Volatile private var backgroundGone = false
    private var previousBindings: List<TorqueService> = emptyList()
    internal fun torqueSelected(context: Context): Boolean {
        val settings = context.getSharedPreferences("runtime_settings", Context.MODE_PRIVATE)
        // Legacy installations only have Torque as a persistent provider.
        return QueenPostInstallPolicy.restartAllowed(
            settings.getString("obdSource", "torque").equals("torque", ignoreCase = true),
            ObdTrial.busy || ObdTrial.reserved,
            settings.getBoolean("simulateEcuData", false) || BuildConfig.SIMULATE_METRICS)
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
        val owners = TorqueRefresher.pauseAllForQueenUpdate()
        if (!torqueSelected(context)) {
            backgroundGone = true
            DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN",
                "stage=skipped_torque_force_restart owners=$owners reason=source_not_torque")
            return true
        }
        val stopped = context.stopService(Intent(context, BackgroundFuelService::class.java))
        if (!stopped) backgroundGone = true
        // Cancellation stops future schedules, but not a Binder call already in progress.
        repeat(100) {
            if (backgroundGone && TorqueRecoveryGate.idle() && TorqueRefresher.allQueenWorkersIdle() &&
                CoreAplPidAcquisition.allQueenWorkersStopped()) {
                val wrapperBindings = TorqueServiceWrapper.releaseAllForQueenUpdate()
                previousBindings = TorqueService.releaseForQueenUpdate()
                DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN",
                    "stage=confirmed owners=$owners bindings=${previousBindings.size} wrapperBindings=$wrapperBindings backgroundStopped=$backgroundGone")
                return true
            }
            delay(100L)
        }
        DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN", "stage=timeout")
        restore(context)
        return false
    }

    fun restore(context: Context) {
        if (!preparing) return
        preparing = false
        TorqueService.restoreAfterQueenCancel(previousBindings)
        TorqueServiceWrapper.restoreAfterQueenCancel()
        TorqueRefresher.restoreAfterQueenCancel()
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
