package com.aatorque.stats

/** Startup indicator eligibility follows the projection, not a dashboard instance. Main thread only. */
internal class StartupBatterySession {
    private var active = false
    private var finished = false
    private var shown = false

    fun start() {
        if (active) return
        active = true
        finished = false
        shown = false
    }

    fun end() {
        active = false
        finished = false
        shown = false
    }

    fun ecuConnected() {
        if (active) finished = true
    }

    fun waiting(connectingEcu: Boolean): Boolean {
        if (active && shown && !connectingEcu) finished = true
        return active && !finished && connectingEcu
    }

    fun displayed() {
        if (active && !finished) shown = true
    }

    fun displayLeft() {
        if (active && shown) finished = true
    }
}

/** Exactly one icon in the existing header slot. */
object HeaderStatus {
    enum class Icon { NONE, BROKEN_LINK, BATTERY, ENGINE_OFF, ENGINE_UNKNOWN, APL }
    enum class Discharge { UNKNOWN, ON_TARGET, OVER_TARGET }
    const val DISCHARGE_TARGET = 0.50
    private val startupBattery = StartupBatterySession()

    fun projectionStarted() = startupBattery.start()
    fun projectionEnded() = startupBattery.end()
    fun ecuConnected() = startupBattery.ecuConnected()
    fun batteryWaiting(connectingEcu: Boolean) = startupBattery.waiting(connectingEcu)
    fun batteryDisplayed() = startupBattery.displayed()
    fun displayLeft() = startupBattery.displayLeft()

    fun discharge(rate: Double?): Discharge = when {
        rate == null || !rate.isFinite() || rate < 0.0 -> Discharge.UNKNOWN
        rate <= DISCHARGE_TARGET -> Discharge.ON_TARGET
        else -> Discharge.OVER_TARGET
    }

    fun select(broken: Boolean, engine: EngineState.State, aplEnabled: Boolean,
               batteryWaiting: Boolean = false): Icon = when {
        broken -> Icon.BROKEN_LINK
        batteryWaiting -> Icon.BATTERY
        engine == EngineState.State.OFF -> Icon.ENGINE_OFF
        engine == EngineState.State.UNKNOWN -> Icon.ENGINE_UNKNOWN
        engine == EngineState.State.RUNNING && aplEnabled -> Icon.APL
        engine == EngineState.State.DISCONNECTED && aplEnabled -> Icon.APL
        else -> Icon.NONE
    }
}
