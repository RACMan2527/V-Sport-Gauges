package com.aatorque.stats

/** Startup indicator eligibility follows the projection, not a dashboard instance. Main thread only. */
internal class StartupBatterySession {
    private var active = false
    private var finished = false
    private var shown = false
    private var shownAt = -1L

    fun start() {
        if (active) return
        active = true
        finished = false
        shown = false
        shownAt = -1L
    }

    fun end() {
        active = false
        finished = false
        shown = false
        shownAt = -1L
    }

    fun waiting(connectingEcu: Boolean, now: Long, dashboardConnected: Boolean = false): Boolean {
        if (!active || finished) return false
        // A fast ECU connection must not consume the startup indication before a frame is visible.
        if (shown && !connectingEcu && !dashboardConnected) {
            finished = true
            return false
        }
        if (dashboardConnected && shown && now - shownAt >= MIN_VISIBLE_MS) {
            finished = true
            return false
        }
        return connectingEcu || dashboardConnected
    }

    fun displayed(now: Long) {
        if (active && !finished && !shown) {
            shown = true
            shownAt = now
        }
    }

    private companion object { const val MIN_VISIBLE_MS = 1600L }

    fun displayLeft() {
        if (active && shown) finished = true
    }
}

/** Presentation-only per dashboard view. A shared ECU connection can lag
 * CONNECTED during startup, or predate the dashboard by many seconds. */
internal class HeaderConnectionSession {
    data class Result(val rawFault: Boolean, val engine: EngineState.State)
    private var readySince: Long? = null
    private var unknownSince: Long? = null
    private var established = false
    private var mismatchSince: Long? = null

    fun reset() {
        readySince = null
        unknownSince = null
        established = false
        mismatchSince = null
    }

    fun evaluate(now: Long, dashboardConnected: Boolean, engine: EngineState.State,
                 stopped: Boolean, connectionAgeMs: Long?, torqueTimedOut: Boolean,
                 communicationFault: Boolean): Result {
        val sharedReady = dashboardConnected && connectionAgeMs != null &&
            engine != EngineState.State.DISCONNECTED
        if (!sharedReady) {
            readySince = null
            unknownSince = null
            // CONNECTED alone is not evidence of a lost link: the shared
            // background monitor may not have observed its initial connection.
            val mismatch = dashboardConnected && engine == EngineState.State.DISCONNECTED
            val lost = if (mismatch) {
                val since = mismatchSince ?: now.also { mismatchSince = it }
                established || now - since >= HeaderStatus.ENGINE_STARTUP_GRACE_MS
            } else {
                mismatchSince = null
                false
            }
            return Result(torqueTimedOut || lost, EngineState.State.DISCONNECTED)
        }
        mismatchSince = null
        val readyAt = readySince ?: now.also { readySince = it }
        val age = minOf(connectionAgeMs!!, (now - readyAt).coerceAtLeast(0L))
        val settled = age >= HeaderStatus.ENGINE_STARTUP_GRACE_MS
        if (settled || (engine == EngineState.State.RUNNING && !stopped)) established = true
        if (engine == EngineState.State.UNKNOWN && !stopped) {
            if (unknownSince == null) unknownSince = now
        } else unknownSince = null
        val unknownSettled = unknownSince?.let { now - it >= HeaderStatus.ENGINE_STARTUP_GRACE_MS } ?: true
        val display = HeaderStatus.engineForDisplay(true, engine, stopped, age)
        return Result(settled && communicationFault,
            if (display == EngineState.State.UNKNOWN && !unknownSettled)
                EngineState.State.DISCONNECTED else display)
    }
}

/** Exactly one icon in the existing header slot. */
object HeaderStatus {
    enum class Icon { NONE, BROKEN_LINK, BATTERY, ENGINE_OFF, ENGINE_UNKNOWN, APL, ROAD_DATABASE, UPDATE }
    enum class Discharge { UNKNOWN, ON_TARGET, OVER_TARGET }
    const val DISCHARGE_TARGET = 0.50

    /** Shared header pulse: 30–100% opacity, 1.6-second period. */
    fun pulseAlpha(now: Long): Float {
        val phase = now % 1600L / 1600.0
        return (0.65 + 0.35 * kotlin.math.cos(phase * 2.0 * Math.PI)).toFloat()
    }
    /** Active recording keeps its existing red priority. Otherwise an unread save
     * remains green even when recorder readiness or session state changes. */
    fun aplSavePulse(state: AplRecorder.State, unread: Boolean): Boolean =
        unread && state != AplRecorder.State.RECORDING

    private val startupBattery = StartupBatterySession()

    internal val indicatorAttention = HeaderIndicatorAttention()

    fun projectionStarted() {
        startupBattery.start()
        indicatorAttention.reset()
    }
    fun projectionEnded() {
        startupBattery.end()
        indicatorAttention.reset()
    }
    fun batteryWaiting(connectingEcu: Boolean, now: Long, dashboardConnected: Boolean) =
        startupBattery.waiting(connectingEcu, now, dashboardConnected)
    fun batteryDisplayed(now: Long) = startupBattery.displayed(now)
    fun displayLeft() = startupBattery.displayLeft()

    fun discharge(rate: Double?): Discharge = when {
        rate == null || !rate.isFinite() || rate < 0.0 -> Discharge.UNKNOWN
        rate <= DISCHARGE_TARGET -> Discharge.ON_TARGET
        else -> Discharge.OVER_TARGET
    }

    internal const val ENGINE_STARTUP_GRACE_MS = 10_000L

    /** Presentation only: suppress startup OFF/UNKNOWN until the shared ECU
     * connection has settled. RUNNING may enable APL as soon as established.
     * DISCONNECTED here also represents temporarily hidden header indicators. */
    internal fun engineForDisplay(dashboardConnected: Boolean, engine: EngineState.State,
                                  stopped: Boolean, connectionAgeMs: Long?): EngineState.State = when {
        !dashboardConnected || engine == EngineState.State.DISCONNECTED || connectionAgeMs == null ->
            EngineState.State.DISCONNECTED
        engine == EngineState.State.RUNNING && !stopped -> EngineState.State.RUNNING
        connectionAgeMs < ENGINE_STARTUP_GRACE_MS -> EngineState.State.DISCONNECTED
        stopped -> EngineState.State.OFF
        else -> engine
    }

    internal fun aplEligible(engine: EngineState.State): Boolean =
        engine == EngineState.State.RUNNING

    fun select(broken: Boolean, engine: EngineState.State, aplEnabled: Boolean,
               batteryWaiting: Boolean = false, roadDatabaseActive: Boolean = false): Icon = when {
        roadDatabaseActive -> Icon.ROAD_DATABASE
        broken -> Icon.BROKEN_LINK
        batteryWaiting -> Icon.BATTERY
        engine == EngineState.State.OFF -> Icon.ENGINE_OFF
        engine == EngineState.State.UNKNOWN -> Icon.ENGINE_UNKNOWN
        engine == EngineState.State.RUNNING && aplEnabled -> Icon.APL
        else -> Icon.NONE
    }
    /** Stable priority; compact visible icons into at most three header positions. */
    fun visibleIcons(broken: Boolean, engine: EngineState.State, aplEnabled: Boolean,
                     batteryWaiting: Boolean, roadDatabaseActive: Boolean, update: Boolean): List<Icon> {
        val icons = mutableListOf<Icon>()
        if (broken) icons += Icon.BROKEN_LINK
        if (batteryWaiting) icons += Icon.BATTERY
        if (engine == EngineState.State.OFF) icons += Icon.ENGINE_OFF
        if (engine == EngineState.State.UNKNOWN) icons += Icon.ENGINE_UNKNOWN
        if (aplEnabled && aplEligible(engine)) icons += Icon.APL
        if (roadDatabaseActive) icons += Icon.ROAD_DATABASE
        if (update) icons += Icon.UPDATE
        return icons
    }

}
