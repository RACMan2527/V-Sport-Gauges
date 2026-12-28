package com.aatorque.stats

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/** Runs before any incoming-process Torque clients can bind. Uses Torque's own
 * graceful quit broadcast (not a privileged Android force-stop), followed by
 * the same binding-based startup used by the existing recovery ladder. */
internal object QueenPostInstallRestart {
    private const val STORE = "queen_post_install_restart"
    private const val TAG = "QUEEN_POST_INSTALL_TORQUE"
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var graceUntil = 0L
    private var completed: (() -> Unit)? = null
    private var evidenceStarted = -1L
    private var delivery: QueenPostInstallDelivery? = null

    private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    /** Record both phone and Quick Controls installs before Android can kill us. */
    fun arm(context: Context, target: String, previousUpdateTime: Long): Boolean =
        store(context).edit().putString("target", target).putLong("previous", previousUpdateTime)
            .putBoolean("restart_torque", QueenUpdateShutdown.torqueSelected(context))
            .putLong("requested_at", System.currentTimeMillis()).commit()

    fun clearArm(context: Context) {
        store(context).edit().remove("target").remove("previous").remove("restart_torque").remove("requested_at").commit()
    }

    fun initialize(context: Context, installed: String?, updated: Long, verifiedQuick: Boolean) {
        val prefs = store(context)
        val requestedAt = prefs.getLong("requested_at", 0L)
        val verified = verifiedQuick || QueenPostInstallPolicy.verified(
            prefs.getString("target", null), prefs.getLong("previous", 0L), installed, updated, requestedAt)
        if (!verified) {
            if (requestedAt > 0L && System.currentTimeMillis() - requestedAt > QueenPostInstallPolicy.INSTALL_WINDOW_MS)
                clearArm(context)
            return
        }
        if (!QueenPostInstallPolicy.unclaimed(updated, prefs.getLong("claimed_update", 0L))) return
        val allowed = prefs.getBoolean("restart_torque", true) && QueenUpdateShutdown.torqueSelected(context)
        // At-most-once across process death and same-version reinstalls. Never risk
        // an endless quit loop if Android kills us midway through the restart.
        if (!prefs.edit().putLong("claimed_update", updated).remove("target").remove("previous")
                .remove("restart_torque").remove("requested_at").commit()) {
            DiagnosticLog.event(TAG, "state=skipped reason=claim_persist_failed")
            return
        }
        if (!allowed) {
            DiagnosticLog.event(TAG, "state=skipped reason=source_not_torque installedAt=$updated")
            return
        }
        val app = context.applicationContext
        if (!TorqueRecoveryGate.begin()) {
            DiagnosticLog.event(TAG, "state=skipped reason=recovery_gate_busy")
            return
        }
        if (!TorqueRecoveryGate.idle() || TelemetryService.recovering()) {
            TorqueRecoveryGate.end()
            DiagnosticLog.event(TAG, "state=skipped reason=active_recovery_or_reads")
            return
        }
        running = true
        PidCatalogService.suspendForRecovery()
        TelemetryService.suspendForRecovery()
        var quitObserved = false
        var launchObserved = false
        var registered = false
        val lifecycle = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    "org.prowl.torque.APP_QUITTING" -> quitObserved = true
                    "org.prowl.torque.APP_LAUNCHED" -> launchObserved = true
                }
                DiagnosticLog.event(TAG, "state=lifecycle action=${intent?.action}")
            }
        }
        try {
            ContextCompat.registerReceiver(app, lifecycle, IntentFilter().apply {
                addAction("org.prowl.torque.APP_QUITTING")
                addAction("org.prowl.torque.APP_LAUNCHED")
            }, ContextCompat.RECEIVER_EXPORTED)
            registered = true
        } catch (e: Exception) {
            DiagnosticLog.event(TAG, "state=lifecycle_unavailable type=${e.javaClass.simpleName}")
        }
        val result = runCatching { TelemetryService().requestQuit(app) }
        DiagnosticLog.event(TAG, "state=quit_requested version=$installed installedAt=$updated sent=${result.isSuccess}")
        handler.postDelayed({
            // Resume the normal, deferred clients only after the quit delay.
            evidenceStarted = SystemClock.elapsedRealtime()
            delivery = QueenPostInstallDelivery()
            graceUntil = evidenceStarted + QueenPostInstallPolicy.STARTUP_GRACE_MS
            TorqueRecoveryGate.end()
            TelemetryService.resumeAfterRecovery()
            PidCatalogService.resumeAfterRecovery()

            // A package-replaced broadcast can start this process before AA or
            // phone UI exists. One transient, read-free bind ensures Torque is
            // actually asked to start even when no normal client has arrived.
            var bound = false
            var finished = false
            lateinit var connection: ServiceConnection
            fun finish(ipc: Boolean) {
                if (finished) return
                finished = true
                if (bound) runCatching { app.unbindService(connection) }
                if (registered) runCatching { app.unregisterReceiver(lifecycle) }
                running = false
                DiagnosticLog.event(TAG, "state=rebind_result ipcConnected=$ipc quitObserved=$quitObserved launchObserved=$launchObserved pidVerification=awaiting_running_ecu")
                completed?.invoke()
                completed = null
            }
            connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, service: IBinder) { finish(true) }
                override fun onServiceDisconnected(name: ComponentName) = Unit
                override fun onNullBinding(name: ComponentName) { finish(false) }
                override fun onBindingDied(name: ComponentName) { finish(false) }
            }
            bound = runCatching {
                TorqueAccess.bind { app.bindService(Intent().setClassName("org.prowl.torque", "org.prowl.torque.remote.TorqueService"),
                    connection, Context.BIND_AUTO_CREATE) }
            }.getOrDefault(false)
            if (!bound) finish(false)
            else handler.postDelayed({ finish(false) }, QueenPostInstallPolicy.BIND_TIMEOUT_MS)
        }, QueenPostInstallPolicy.QUIT_DELAY_MS)
    }

    /** The package-replaced receiver keeps the process alive during this short operation. */
    fun finishWhenRestartEnds(done: () -> Unit) {
        if (!running) done() else completed = done
    }

    fun suppressesConnectionFault(now: Long): Boolean = running || now < graceUntil

    fun observeUnavailable(now: Long) {
        val check = delivery ?: return
        val outcome = check.observe(now, false, emptySet(), emptySet(), emptySet()) ?: return
        DiagnosticLog.event(TAG, "state=pid_verification result=$outcome reason=interrupted_delivery")
        delivery = null
    }

    /** Called by the existing background readiness pass, with no extra PID reads.
     * Require post-install source evidence for standard and learned custom PIDs. */
    fun observeDelivery(now: Long, engineRunning: Boolean, coreMissing: Collection<String>,
                        gaugePids: Set<String>, evidence: PidHealthEvidence) {
        if (!engineRunning) {
            observeUnavailable(now)
            return
        }
        val check = delivery ?: return
        val targets = gaugePids.intersect(evidence.learned)
        val pending = evidence.pending((CorePidInventory.ids + targets).associateWith { null }, evidenceStarted)
        val corePending = coreMissing.toSet() + pending.intersect(CorePidInventory.ids)
        val customPending = pending.intersect(targets)
        val outcome = check.observe(now, true, corePending, targets, customPending) ?: return
        DiagnosticLog.event(TAG, "state=pid_verification result=$outcome corePending=${corePending.sorted().joinToString(";")} customTargets=${targets.sorted().joinToString(";")} customPending=${customPending.sorted().joinToString(";")}")
        delivery = null
    }
}

/** Android sends this only for our own replacement. App initialization verifies
 * the Queen transaction before this receiver holds the process for the restart. */
class QueenPackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        QueenPostInstallRestart.finishWhenRestartEnds { pending.finish() }
    }
}
