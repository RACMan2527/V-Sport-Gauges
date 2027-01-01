package com.aatorque.stats

import com.aatorque.stats.obd.GmRoute

/** Remote-start diagnostic marker and exclusion of retired experimental PID aliases. */
internal object SourceIgnition {
    @Volatile var appliedEpoch = 0L

    const val REQUEST = "22F085"

    /** Observed on the 2023 Escalade: 00 Off, 01 ACC, 02 Run, 04 Propulsion.
     * Remote-start byte is not yet verified; preserve independently running RPM. */
    data class PowerSample(val byte: Int, val at: Long) {
        fun fresh(now: Long) = now-at in 0L..10000L
        val expectsPids: Boolean? get() = when (byte) {
            0 -> false
            1, 2, 4 -> true
            else -> null
        }
        val modeName: String? get() = when (byte) {
            0 -> "Off"; 1 -> "ACC"; 2 -> "Run"; 4 -> "Propulsion"; else -> null
        }
        val display: String get() {
            val hex = byte.toString(16).uppercase().padStart(2,'0')
            val name = when (byte) {
                0 -> "Off"
                1 -> "ACC"
                2 -> "Run"
                4 -> "Propulsion"
                else -> "Unknown"
            }
            return "0x$hex · $name"
        }
    }

    /** Engine state remains physical; ignition describes electrical eligibility.
     * Positive qualified RPM can corroborate remote start even with Off reported.
     * Missing or unknown ignition delegates to the established RPM/runtime path. */
    fun engineState(power: PowerSample?, fallback: EngineState.State, freshRpm: Double?): EngineState.State {
        if (fallback == EngineState.State.DISCONNECTED) return fallback
        if (power?.expectsPids == null) return fallback
        if (fallback == EngineState.State.RUNNING || (freshRpm ?: 0.0) > 0.0) return fallback
        return if (power.expectsPids == false) EngineState.State.OFF else fallback
    }

    fun displayState(power: PowerSample?, state: EngineState.State): String? {
        val name = power?.modeName ?: return null
        return when (state) {
            EngineState.State.DISCONNECTED -> null
            EngineState.State.RUNNING -> "Running"
            EngineState.State.OFF -> name
            EngineState.State.UNKNOWN -> "$name · RPM?"
        }
    }

    // An Off byte by itself is insufficient. A running remote-start engine
    // or a moving vehicle must continue normal telemetry.
    fun checkPower(frame: PhysicalFrame) = (frame.rpm ?: 0.0) == 0.0 && (frame.kph ?: 0.0) == 0.0
    fun active(frame: PhysicalFrame) = (frame.rpm ?: 0.0) > 300.0 || (frame.kph ?: 0.0) > 0.0
    fun pollPower(frame: PhysicalFrame) = (frame.rpm ?: 0.0) > 0.0 || (frame.kph ?: 0.0) > 0.0

    fun standby(power: PowerSample?, now: Long, rpm: Double?, kph: Double?): Boolean =
        power != null && power.fresh(now) && power.byte == 0 &&
            (rpm == null || rpm == 0.0) && (kph == null || kph == 0.0)

    fun decode(raw: String, at: Long): PowerSample? =
        GmRoute.BODY.data(REQUEST,raw,1)?.singleOrNull()?.let { PowerSample(it,at) }

    // Exclude both automatic and explicit-header imports, including saved Torque suffixes.
    fun retired(id: String): Boolean {
        val code = id.substringBefore(',').trim().lowercase().removePrefix("torque_").removePrefix("0x")
        return code == "22207e" || code == "2220d0"
    }
}
