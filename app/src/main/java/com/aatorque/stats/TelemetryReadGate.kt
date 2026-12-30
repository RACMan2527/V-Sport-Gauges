package com.aatorque.stats

/** Synchronizes snapshot readers independently of adapter I/O. */
internal object TelemetryReadGate {
    @Volatile var paused = false
        private set
    @Volatile var generation = 0L
        private set
    @Volatile var resumedAtMs = Long.MIN_VALUE
        private set
    private var readers = 0
    private val depth = ThreadLocal.withInitial { 0 }

    @Synchronized fun enter(): Boolean {
        val n = depth.get() ?: 0
        if (paused && n == 0) return false
        depth.set(n + 1)
        readers++
        return true
    }
    @Synchronized fun leave() {
        val n = depth.get() ?: 0
        check(n > 0 && readers > 0)
        if (n == 1) depth.remove() else depth.set(n - 1)
        readers--
    }
    @Synchronized fun begin(): Boolean {
        if (paused) return false
        paused = true
        generation++
        return true
    }
    @Synchronized fun idle(): Boolean = readers == 0
    @Synchronized fun end(nowMs: Long = Long.MIN_VALUE) {
        if (paused) resumedAtMs = nowMs
        paused = false
    }
}

internal object RecoveryEngineEligibility {
    fun permits(engine: EngineState.State, accConfirmed: Boolean, inferredShutdown: Boolean): Boolean =
        !accConfirmed && !inferredShutdown &&
            (engine == EngineState.State.RUNNING || engine == EngineState.State.UNKNOWN)
}

internal fun isDerivedPid(pid: String) = pid.startsWith("ff", ignoreCase = true)
