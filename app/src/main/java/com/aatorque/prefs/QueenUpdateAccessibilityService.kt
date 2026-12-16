package com.aatorque.prefs

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.PowerManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.aatorque.stats.DiagnosticLog

/**
 * Approves only the short-lived, validated QueenInstaller update transaction.
 * It never acts unless QueenInstaller has armed the exact resolved system installer package.
 */
class QueenUpdateAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private val rescan = Runnable { inspectInstaller() }
    private val phonePresent = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            inspectInstaller()
            handler.removeCallbacks(rescan)
            handler.postDelayed(rescan, 750L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!registered) {
            ContextCompat.registerReceiver(this, phonePresent,
                IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        inspectInstaller()
        handler.postDelayed(rescan, 750L)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName == null) return
        inspectInstaller(event.packageName.toString())
    }

    private fun inspectInstaller(eventPackage: String? = null) {
        if (!QueenInstaller.phoneUnlocked(this)) return
        val arm = QueenInstaller.autoApproveArm(this)
        val completion = QueenInstaller.completionArm()
        if (arm == null && completion == null) return
        val root = rootInActiveWindow ?: return
        val packageName = root.packageName?.toString() ?: return
        if (eventPackage != null && eventPackage != packageName) return
        val texts = mutableListOf<String>()
        collectText(root, texts)
        if (arm != null && QueenAutoApprovePolicy.permits(
                System.currentTimeMillis(), arm.untilMs, arm.installerPackage, packageName, texts
            )) {
            val update = findNode(root) {
                it.isEnabled && it.isClickable && it.isVisibleToUser &&
                    it.text?.toString()?.trim()?.equals("Update", ignoreCase = true) == true
            } ?: return
            QueenInstaller.disarmAutoApprove(this)
            val clicked = update.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            DiagnosticLog.event("QUEEN_AUTO_APPROVE", "installer=$packageName clicked=$clicked")
            return
        }
        if (completion != null && QueenAutoApprovePolicy.permitsCompletion(
                System.currentTimeMillis(), completion.untilMs, completion.installerPackage, packageName, texts
            )) {
            val done = findNode(root) {
                it.isEnabled && it.isClickable && it.isVisibleToUser &&
                    it.text?.toString()?.trim()?.equals("Done", ignoreCase = true) == true
            } ?: return
            val relock = QueenInstaller.relockToken()
            QueenInstaller.clearCompletionArm()
            val clicked = done.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            DiagnosticLog.event("QUEEN_INSTALLER_DONE", "installer=$packageName clicked=$clicked restore_lock=${relock != null}")
            if (clicked && relock != null) handler.postDelayed({ restorePhoneLock(relock, packageName, 0) }, 1500L)
        }
    }

    // Give Android time to dismiss the installer, then restore only the original swipe lock.
    // Do not issue a delayed lock if another transaction has started.
    private fun restorePhoneLock(token: Long, installer: String, attempt: Int) {
        if (!QueenInstaller.relockStillCurrent(token)) return
        if (!QueenInstaller.phoneUnlocked(this)) {
            DiagnosticLog.event("QUEEN_PHONE_RELOCK", "state=already_locked_or_asleep")
            return
        }
        if (rootInActiveWindow?.packageName?.toString() == installer) {
            if (attempt < 6) handler.postDelayed({ restorePhoneLock(token, installer, attempt + 1) }, 500L)
            else DiagnosticLog.event("QUEEN_PHONE_RELOCK_FAILED", "reason=installer_still_visible")
            return
        }
        val accepted = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        DiagnosticLog.event("QUEEN_PHONE_RELOCK", "state=requested accepted=$accepted")
        handler.postDelayed({
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            DiagnosticLog.event("QUEEN_PHONE_RELOCK", "state=observed interactive=${power.isInteractive} locked=${keyguard.isKeyguardLocked}")
        }, 1000L)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (registered) unregisterReceiver(phonePresent)
        registered = false
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    private fun collectText(node: AccessibilityNodeInfo, output: MutableList<String>) {
        if (!node.isVisibleToUser) return
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let(output::add)
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(output::add)
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectText(it, output) }
    }

    private fun findNode(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child -> findNode(child, predicate)?.let { return it } }
        }
        return null
    }
}
