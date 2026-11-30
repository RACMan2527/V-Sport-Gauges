package com.aatorque.stats

/** Independent of APL session lifetime. A repeated cached RPM never renews its age. */
object EngineState {
    enum class State { DISCONNECTED, UNKNOWN, OFF, RUNNING }
    private var connected = false
    private var known = false
    @Synchronized fun connectionKnown(): Boolean = known
    private var confirmedStopped = false
    private var inferredStopped = false
    private var previouslyRunning = false
    private var zeroCount = 0
    @Synchronized fun stopReason(): String = if (inferredStopped) "OFF_INFERRED" else if (confirmedStopped) "OFF_CONFIRMED" else "none"
    @Synchronized fun stoppedForDisplay(): Boolean = confirmedStopped
    private var token = 0L
    private var rpm = 0.0
    private var runningCount = 0
    private var observedAt = 0L
    private var sourceAge = 0L
    @Synchronized fun connection(value: Boolean) {
        known = true
        if (connected == value) return
        connected = value
        if (value) { confirmedStopped = false; inferredStopped = false }
        previouslyRunning = false
        zeroCount = 0
        token = 0L
        runningCount = 0
        observedAt = 0L
    }
    @Synchronized fun observe(value: Double?, timestamp: Long, now: Long, wall: Long) {
        if (!connected || value == null || !value.isFinite() || value !in 0.0..7000.0 ||
            timestamp < 1_000_000_000_000L || timestamp > wall) return
        // Cached idle RPM may indicate shutdown; never renew its freshness.
        if (timestamp == token) {
            if (previouslyRunning && !confirmedStopped && value == rpm &&
                rpm in 0.0..800.0 && wall - timestamp >= 5000L &&
                now - observedAt + sourceAge >= 5000L) {
                confirmedStopped = true
                inferredStopped = true
                runningCount = 0
                zeroCount = 0
            }
            return
        }
        if (timestamp < token || wall - timestamp > 2000L) return
        if (token == 0L || now - observedAt + sourceAge > 5000L) {
            runningCount = 0
            zeroCount = 0
        }
        token = timestamp
        rpm = value
        observedAt = now
        sourceAge = wall - timestamp
        if (value == 0.0) {
            zeroCount = (zeroCount + 1).coerceAtMost(2)
            runningCount = 0
            if (zeroCount >= 2) {
                confirmedStopped = true
                inferredStopped = false
            }
        } else {
            zeroCount = 0
            confirmedStopped = false
            inferredStopped = false
            runningCount = if (value > 300.0) (runningCount + 1).coerceAtMost(2) else 0
            if (runningCount >= 2) previouslyRunning = true
        }
    }
    @Synchronized fun hasFreshRpm(now: Long): Boolean =
        connected && token != 0L && now - observedAt + sourceAge <= 2500L
    // Preserve startup direct validation; suppress retries on known expired RPM.
    @Synchronized fun minimumBlocked(now: Long = android.os.SystemClock.elapsedRealtime()): Boolean =
        confirmedStopped || (connected && token != 0L && now - observedAt + sourceAge > 2000L)
    @Synchronized fun state(now: Long = android.os.SystemClock.elapsedRealtime()): State {
        if (!connected) return State.DISCONNECTED
        if (confirmedStopped) return State.OFF
        if (token == 0L || now - observedAt + sourceAge > 5000L) return State.UNKNOWN
        return when {
            rpm > 300.0 && runningCount >= 2 -> State.RUNNING
            else -> State.UNKNOWN
        }
    }
}
