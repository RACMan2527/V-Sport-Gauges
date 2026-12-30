package com.aatorque.stats

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Record and verify application updates without restarting external services. */
internal object QueenInstallReceipt {
    private const val STORE = "queen_post_install_restart"
    private const val TAG = "QUEEN_POST_INSTALL"

    private fun store(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    /** Record both phone and Quick Controls installs before Android can kill us. */
    fun arm(context: Context, target: String, previousUpdateTime: Long): Boolean =
        store(context).edit().putString("target", target).putLong("previous", previousUpdateTime)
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
        if (!prefs.edit().putLong("claimed_update", updated).remove("target").remove("previous")
                .remove("restart_torque").remove("requested_at").commit()) {
            DiagnosticLog.event(TAG, "state=skipped reason=claim_persist_failed")
            return
        }
        DiagnosticLog.event(TAG, "state=installed installedAt=$updated")
    }

}

/** Process startup verifies the installation in Application.onCreate. */
class QueenPackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
    }
}
