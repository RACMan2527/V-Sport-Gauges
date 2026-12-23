package com.aatorque.stats

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** Verified Queen replacement already released the outgoing app's bindings.
 * Incoming owners bind normally. Never broadcast an unconfirmed Torque quit:
 * the 3.29.13 field log showed repeated service loss after that request.
 * Verify new manager-owned PID evidence without adding a transport client. */
internal object QueenPostInstallRestart {
    private const val STORE = "queen_post_install_restart"
    private const val TAG = "QUEEN_POST_INSTALL_TORQUE"
    private var graceUntil = 0L
    private var evidenceStarted = -1L
    private var delivery: QueenPostInstallDelivery? = null

    private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    /** Record both phone and Quick Controls installs before Android can kill us. */
    fun arm(context: Context, target: String, previousUpdateTime: Long): Boolean =
        store(context).edit().putString("target", target).putLong("previous", previousUpdateTime)
            .putLong("requested_at", System.currentTimeMillis()).commit()

    fun clearArm(context: Context) {
        store(context).edit().remove("target").remove("previous").remove("requested_at").commit()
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
        // At-most-once verification across process death and same-version reinstalls.
        if (!prefs.edit().putLong("claimed_update", updated).remove("target").remove("previous")
                .remove("requested_at").commit()) {
            DiagnosticLog.event(TAG, "state=skipped reason=claim_persist_failed")
            return
        }
        evidenceStarted = SystemClock.elapsedRealtime()
        delivery = QueenPostInstallDelivery()
        graceUntil = evidenceStarted + QueenPostInstallPolicy.STARTUP_GRACE_MS
        DiagnosticLog.event(TAG, "state=normal_bind_only version=$installed installedAt=$updated quitRequested=false reason=unverified_torque_shutdown")
    }

    /** No asynchronous quit or transient startup bind is needed. */
    fun finishWhenRestartEnds(done: () -> Unit) = done()

    fun suppressesConnectionFault(now: Long): Boolean = now < graceUntil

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
 * the Queen transaction; no delayed transport restart is performed. */
class QueenPackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        QueenPostInstallRestart.finishWhenRestartEnds { pending.finish() }
    }
}
