package com.aatorque.stats

/** Presentation only. Raw/converted samples, records and alarms never consume this output. */
internal class VirtualPidSmoother(private val durationMs: Long) {
    companion object {
        private val defaultIds = setOf(
            "vs_VS_ROLLING_MPG", "vs_VS_TRIP3_MPG_DELTA",
            "vs_VS_DAILY_MPG", "vs_VS_TRIP3_MPG",
            "vs_VS_DAILY_AVG_SPEED", "vs_VS_TRIP3_AVG_SPEED", "vs_VS_TANK_AVG_SPEED"
        )
        fun defaultSeconds(pid: String): Int = if (pid in defaultIds) 2 else 0
        fun eligible(pid: String): Boolean =
            VirtualPid.find(pid) != null && !VirtualPid.isSpeedLimitDelta(pid)

        // Old proto3 false values were omitted. Explicit false in the new schema
        // overrides the default; existing enabled statistical modifiers take priority.
        fun enabled(display: com.aatorque.datastore.Display): Boolean =
            if (display.hasModifierEnabled()) display.modifierEnabled else defaultSeconds(display.pid) > 0

        fun type(display: com.aatorque.datastore.Display): Int =
            if (!display.hasModifierEnabled() && defaultSeconds(display.pid) > 0) 3
            else display.modifierType.takeIf { it in 1..3 && (it != 3 || eligible(display.pid)) } ?: 1

        fun window(display: com.aatorque.datastore.Display): Int =
            if (!display.hasModifierEnabled() && defaultSeconds(display.pid) > 0) 2
            else display.modifierWindowSeconds.takeIf { it in 1..3600 } ?: if (type(display) == 3) 2 else 30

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
