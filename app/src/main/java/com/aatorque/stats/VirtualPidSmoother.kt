package com.aatorque.stats

/** Presentation only. Raw/converted samples, records and alarms never consume this output. */
internal class VirtualPidSmoother(private val durationMs: Long) {
    companion object {
        fun eligible(pid: String): Boolean =
            VirtualPid.find(pid) != null && !VirtualPid.isSpeedLimitDelta(pid)

        // No PID can activate a modifier by default. Preserve explicit saved choices.
        fun enabled(display: com.aatorque.datastore.Display): Boolean =
            display.modifierEnabled

        fun type(display: com.aatorque.datastore.Display): Int =
            display.modifierType.takeIf { it in 1..3 && (it != 3 || eligible(display.pid)) } ?: 1

        fun defaultWindow(type: Int): Int = if (type == 3) 2 else 30

        fun window(display: com.aatorque.datastore.Display): Int =
            display.modifierWindowSeconds.takeIf { it in 1..3600 } ?: defaultWindow(type(display))

        fun seconds(display: com.aatorque.datastore.Display): Int =
            if (eligible(display.pid) && enabled(display) && type(display) == 3) window(display) else 0
    }
    private var start = 0.0
    private var target: Double? = null
    private var startedMs = 0L

    @Synchronized fun clear() { target = null }

    @Synchronized fun accept(value: Double, now: Long) {
        if (!value.isFinite()) { clear(); return }
        if (target == value) return
        start = valueAt(now) ?: value
        target = value
        startedMs = now
    }

    @Synchronized fun valueAt(now: Long): Double? {
        val end = target ?: return null
        if (durationMs <= 0L) return end
        val fraction = ((now - startedMs).toDouble() / durationMs).coerceIn(0.0,1.0)
        return start + (end - start) * fraction
    }
}
