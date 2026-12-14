package com.aatorque.stats

/** Dashboard 1 ownership follows configured foreground polling, not screen visibility alone.
 * Lifecycle mutations and callbacks run on the Android main thread.
 */
object PerformancePollingOwnership {
    @Volatile private var foreground = false
    @Volatile private var foregroundDashboard: Int? = null
    @Volatile private var foregroundPolling = false
    private var backgroundChanged: (() -> Unit)? = null

    @Synchronized fun foregroundOpened() {
        foreground = true
        backgroundChanged?.invoke()
    }

    @Synchronized fun foregroundDashboardChanged(index: Int) {
        if (foregroundDashboard == index) return
        foregroundDashboard = index
        foregroundPolling = false
        backgroundChanged?.invoke()
    }

    /** Claim only after DashboardFragment has configured its actual query slots. */
    @Synchronized fun foregroundPollingStarting() {
        if (!foreground || foregroundPolling || foregroundDashboard == null) return
        foregroundPolling = true
        backgroundChanged?.invoke()
    }

    fun shouldPollDashboardOne(): Boolean =
        !(foreground && foregroundPolling && foregroundDashboard == 0)

    @Synchronized fun foregroundClosed() {
        foreground = false
        foregroundPolling = false
        foregroundDashboard = null
        backgroundChanged?.invoke()
    }

    fun isForeground(): Boolean = foreground

    @Synchronized fun registerBackgroundChange(change: () -> Unit) {
        backgroundChanged = change
    }

    @Synchronized fun unregisterBackgroundChange() {
        backgroundChanged = null
    }
}
