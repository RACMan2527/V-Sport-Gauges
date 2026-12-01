package com.aatorque.stats

/** Main-thread state machine; foreground reads are also used by the Binder worker. */
internal class AutoLaunchDisplaySession {
    var active = false
        private set
    @Volatile private var foregroundToken: Any? = null
    private var pendingToken: Any? = null
    private var lastDisplayed = false

    fun isForeground(): Boolean = foregroundToken != null

    /** Start a new projection; an activity may already have resumed. */
    fun start(): Boolean {
        check(!active)
        active = true
        pendingToken = null
        lastDisplayed = isForeground()
        return lastDisplayed
    }

    fun resume(token: Any): Boolean? {
        foregroundToken = token
        pendingToken = null
        if (!active) return null
        lastDisplayed = true
        return true
    }

    fun pause(token: Any): Boolean {
        if (foregroundToken !== token) return false
        foregroundToken = null
        if (!active) return false
        pendingToken = token
        return true
    }

    fun confirmBackground(token: Any): Boolean? {
        if (!active || pendingToken !== token || isForeground()) return null
        pendingToken = null
        lastDisplayed = false
        return false
    }

    /** Disconnect cancels an unconfirmed pause and retains the last confirmed display. */
    fun end(): Boolean? {
        val result = if (active) lastDisplayed else null
        active = false
        foregroundToken = null
        pendingToken = null
        lastDisplayed = false
        return result
    }
}
