package com.aatorque.stats

/** One process-wide circuit for unexpected service loss while driving.
 * Count only the background binding's callbacks, not each consumer's copy of
 * the same Binder death. Never issue a quit to recover an unstable service. */
internal class TorqueDisconnectGuard {
    private val losses = java.util.ArrayDeque<Long>()
    @Volatile var tripped = false
        private set
    private var healthySince = -1L
    private var nextRetryAt = 0L

    @Synchronized fun disconnected(now: Long): Boolean {
        healthySince = -1L
        while (losses.isNotEmpty() && now - losses.peekFirst() > 120_000L) losses.removeFirst()
        losses.addLast(now)
        // Bound memory even in a tight callback loop.
        while (losses.size > 3) losses.removeFirst()
        if (!tripped && losses.size >= 3) {
            tripped = true
            nextRetryAt = now + 120_000L
            return true
        }
        return false
    }

    /** An explicit automatic rebind is distinct from Android's existing bound
     * service reconnect. Do not tear down a working binder or accelerate a crash loop. */
    @Synchronized fun allowRetry(now: Long): Boolean {
        if (!tripped) return true
        if (now < nextRetryAt) return false
        nextRetryAt = now + 120_000L
        return true
    }

    /** Release the circuit only on continuously healthy shared PID evidence. */
    @Synchronized fun observe(now: Long, healthy: Boolean): Boolean {
        if (!tripped) return false
        if (!healthy) { healthySince = -1L; return false }
        if (healthySince < 0L) healthySince = now
        if (now - healthySince < 60_000L) return false
        reset()
        return true
    }

    @Synchronized fun reset() {
        losses.clear()
        tripped = false
        healthySince = -1L
        nextRetryAt = 0L
    }
}

internal object TorqueTransportCircuit {
    val guard = TorqueDisconnectGuard()
}
