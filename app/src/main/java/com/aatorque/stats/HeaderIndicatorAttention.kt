package com.aatorque.stats

/** Presentation only: clocks run on the existing header pass, not a new worker. */
internal class HeaderIndicatorAttention {
    val apl = AplReadyNotice()
    val delivery = PidRecoveryNotice()
    val polling = PidRecoveryNotice()
    fun reset() {
        apl.reset()
        delivery.reset()
        polling.reset()
    }
}

internal class AplReadyNotice {
    private var state: AplRecorder.State? = null
    private var revision = 0L
    private var unread = false
    private var shownAt: Long? = null

    fun reset() {
        state = null
        revision = 0L
        unread = false
        shownAt = null
    }

    private fun ready() = !unread &&
        (state == AplRecorder.State.ARMED || state == AplRecorder.State.SAVED)

    fun visible(allowed: Boolean, next: AplRecorder.State, changedAt: Long,
                hasUnread: Boolean, now: Long): Boolean {
        if (!allowed) {
            reset()
            return false
        }
        if (next != state || changedAt != revision || hasUnread != unread) {
            state = next
            revision = changedAt
            unread = hasUnread
            shownAt = null
        }
        // Buffering, active recording and an unacknowledged save are never
        // timed out. After acknowledgement, SAVED is ready for the next event.
        return !ready() || (shownAt?.let { now - it < 15_000L } ?: true)
    }

    fun displayed(now: Long) {
        if (ready() && shownAt == null) shownAt = now
    }
}

internal class PidRecoveryNotice {
    private var recoveryAt: Long? = null
    private var shownAt: Long? = null

    fun reset() {
        recoveryAt = null
        shownAt = null
    }

    /**
     * Keep the actual alert colors while degraded. A confirmed change back
     * to healthy gets a brief blue recovery confirmation. HIDDEN at startup
     * or while learning is not evidence of a recovered PID.
     */
    fun displayMode(allowed: Boolean, mode: PollingPerformanceMonitor.Mode,
                    changedAt: Long, healthy: Boolean, now: Long): PollingPerformanceMonitor.Mode {
        val hidden = PollingPerformanceMonitor.Mode.HIDDEN
        if (!allowed) {
            reset()
            return hidden
        }
        if (mode != hidden) {
            reset()
            return mode
        }
        if (!healthy || changedAt <= 0L) {
            reset()
            return hidden
        }
        if (recoveryAt != changedAt) {
            recoveryAt = changedAt
            shownAt = null
        }
        return if (shownAt?.let { now - it < 15_000L } != false)
            PollingPerformanceMonitor.Mode.BLUE else hidden
    }

    fun displayed(now: Long) {
        if (recoveryAt != null && shownAt == null) shownAt = now
    }
}
