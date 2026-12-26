package com.aatorque.stats

/** A package replacement, including reinstall of the same version, is identified
 * by Android's installed package timestamp, not merely by an app launch. */
internal object QueenPostInstallPolicy {
    const val INSTALL_WINDOW_MS = 15 * 60_000L
    const val QUIT_DELAY_MS = 5_000L
    const val BIND_TIMEOUT_MS = 3_000L

    fun restartAllowed(torqueDefault: Boolean, trialActive: Boolean, simulated: Boolean) =
        torqueDefault && !trialActive && !simulated

    const val STARTUP_GRACE_MS = 5_000L

    fun verified(target: String?, previous: Long, installed: String?, updated: Long,
                 requestedAt: Long? = null): Boolean =
        !target.isNullOrBlank() && target == installed && previous > 0L && updated > previous &&
            (requestedAt == null || (requestedAt > 0L && updated >= requestedAt &&
                updated - requestedAt <= INSTALL_WINDOW_MS))

    fun verifiedQuick(stage: String?, target: String?, previous: Long, installed: String?,
                      updated: Long, verifiedUpdate: Long): Boolean =
        (stage == "launch_requested" || stage == "launched" ||
            (stage == "verified" && verifiedUpdate == updated)) &&
            verified(target, previous, installed, updated)

    fun unclaimed(updated: Long, claimed: Long): Boolean = updated > 0L && updated > claimed
}

/** Passive verification; do not call a PID cache hit or a successful bind a recovery. */
internal class QueenPostInstallDelivery {
    private var firstRunning = -1L
    private var reported = false
    private var healthySince = -1L
    private var stableTargets = emptySet<String>()
    fun observe(now: Long, running: Boolean, coreMissing: Set<String>,
                customTargets: Set<String>, customMissing: Set<String>): String? {
        if (reported) return null
        if (!running) {
            healthySince = -1L
            stableTargets = emptySet()
            // Wait for initial engine operation, but never restart the wall-clock
            // verification budget on a disconnect after running was observed.
            if (firstRunning >= 0L && now - firstRunning >= 60_000L) {
                reported = true
                return "not_verified_interrupted"
            }
            return null
        }
        if (firstRunning < 0L) firstRunning = now
        if (coreMissing.isNotEmpty() || customMissing.isNotEmpty()) {
            healthySince = -1L
            stableTargets = emptySet()
        } else if (healthySince < 0L || stableTargets != customTargets) {
            healthySince = now
            stableTargets = customTargets.toSet()
        }
        val stable = healthySince >= 0L && now - healthySince >= 10_000L
        if (stable && customTargets.isNotEmpty()) {
            reported = true
            return "verified_fresh_core_and_custom"
        }
        if (now - firstRunning < 60_000L) return null
        reported = true
        return if (stable && customTargets.isEmpty()) "verified_core_custom_not_observed" else "not_verified"
    }
}
