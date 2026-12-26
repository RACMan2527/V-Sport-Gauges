package com.aatorque.stats

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.delay

/** Serialized, fail-closed shutdown barrier for Queen's package replacement. */
object QueenUpdateShutdown {
    @Volatile private var preparing = false
    @Volatile private var backgroundGone = false
    // Temporary compatibility mode for the Torque Pro licensing outage. Keep Torque's
    // process alive across Queen installs; only pause V-Sport polling while Android replaces us.
    private const val SUPPRESS_TORQUE_FORCE_RESTART = true
    private var previousBindings: List<TorqueService> = emptyList()
    internal fun torqueForceRestartSuppressedForTest(): Boolean = SUPPRESS_TORQUE_FORCE_RESTART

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
        if (SUPPRESS_TORQUE_FORCE_RESTART) {
            // Do not stop BackgroundFuelService or release Torque bindings. On this device,
            // that sequence causes Torque's service/process to restart and immediately hit
            // its broken online license check. Android will replace this app process itself.
            backgroundGone = true
            DiagnosticLog.event("QUEEN_TORQUE_SHUTDOWN",
                "stage=skipped_torque_force_restart owners=$owners reason=temporary_torque_license_outage")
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
