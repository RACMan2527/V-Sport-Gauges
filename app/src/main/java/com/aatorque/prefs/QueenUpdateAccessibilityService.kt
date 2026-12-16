package com.aatorque.prefs

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.aatorque.stats.DiagnosticLog

/**
 * Approves only the short-lived, validated Queen Installer update transaction.
 * It never acts unless QueenInstaller has armed the exact resolved system installer package.
 */
class QueenUpdateAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        val arm = QueenInstaller.autoApproveArm(this) ?: return
        val root = rootInActiveWindow ?: return
        val texts = mutableListOf<String>()
        collectText(root, texts)
        if (!QueenAutoApprovePolicy.permits(
                System.currentTimeMillis(), arm.untilMs, arm.installerPackage, packageName, texts
            )
        ) return

        val update = findNode(root) {
            it.isEnabled && it.isClickable && it.text?.toString()?.trim()
                ?.equals("Update", ignoreCase = true) == true
        } ?: return
        // Consume before acting so repeated content-change events cannot approve anything else.
        QueenInstaller.disarmAutoApprove(this)
        val clicked = update.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        DiagnosticLog.event("QUEEN_AUTO_APPROVE", "installer=$packageName clicked=$clicked")
    }

    override fun onInterrupt() = Unit

    private fun collectText(node: AccessibilityNodeInfo, output: MutableList<String>) {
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
