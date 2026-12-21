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

    /** A cold start and an overlapping projection share a pending lookup. */
    fun request(): Boolean {
        if (pending) return false
        pending = true
        return true
    }

    fun complete(version: String, available: Boolean) {
        pending = false
        publish(version, available)
    }

    fun manualResult(version: String, available: Boolean) {
        // A manual lookup may find a release published since the startup check.
        // Do not pulse again for repeated identical manual checks.
        if (available != updateAvailable || (available && version != versionName)) {
            publish(version, available)
        }
    }

    private fun publish(version: String, available: Boolean) {
        versionName = version
        updateAvailable = available
        shownAt = null
    }

    fun visible(now: Long): Boolean = versionName != null && (updateAvailable || pulsing(now))

    fun pulsing(now: Long): Boolean = versionName != null &&
        (shownAt?.let { now - it < 15_000L } ?: true)

    /** The pulse clock begins only after the FIFO manager actually displays the icon. */
    fun displayed(now: Long): Boolean {
        if (versionName == null || shownAt != null) return false
        shownAt = now
        return true
    }
}
