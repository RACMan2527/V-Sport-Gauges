package com.aatorque.stats

/** Main-thread release-check and display state, independent of network and dashboard lifetime. */
internal class StartupReleaseStatus {
    var pending = false
        private set
    var versionName: String? = null
        private set
    var updateAvailable = false
        private set
    private var shownAt: Long? = null
    private var projected = false
    private var refreshPending = false

    fun projectionStarted(): Boolean {
        if (projected) return false
        projected = true
        return true
    }

    /** Cancel only an automatic mid-session refresh, not startup/projection lookup. */
    fun projectionEnded(): Boolean {
        projected = false
        return cancelRefresh()
    }

    fun cancelRefresh(): Boolean {
        if (!refreshPending) return false
        refreshPending = false
        pending = false
        return true
    }

    fun refreshDelayMs(): Long? = if (projected && !pending && !updateAvailable) 300_000L else null

    fun requestRefresh(): Boolean {
        if (refreshDelayMs() == null || !request()) return false
        refreshPending = true
        return true
    }

    /** A cold start and an overlapping projection share a pending lookup. */
    fun request(): Boolean {
        if (pending) return false
        pending = true
        return true
    }

    fun complete(version: String, available: Boolean) {
        pending = false
        refreshPending = false
        // Rechecking an identical release must not restart its pulse clock.
        if (version != versionName || available != updateAvailable) publish(version, available)
    }

    /** A completed manual lookup supersedes any in-flight automatic lookup. */
    fun manualResult(version: String, available: Boolean): Boolean {
        val superseded = pending
        pending = false
        refreshPending = false
        // Do not pulse again for repeated identical results.
        if (version != versionName || available != updateAvailable) publish(version, available)
        return superseded
    }

    private fun publish(version: String, available: Boolean) {
        versionName = version
        updateAvailable = available
        shownAt = null
    }

    fun visible(): Boolean = updateAvailable

    fun pulsing(now: Long): Boolean = updateAvailable &&
        (shownAt?.let { now - it < 15_000L } ?: true)

    /** The pulse clock begins only after the FIFO manager actually displays the icon. */
    fun displayed(now: Long): Boolean {
        if (!updateAvailable || shownAt != null) return false
        shownAt = now
        return true
    }
}
