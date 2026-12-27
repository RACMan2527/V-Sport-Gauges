package com.aatorque.stats

import com.aatorque.stats.obd.GmRoute

/** Remote-start diagnostic marker and exclusion of retired experimental PID aliases. */
internal object IgnitionDiagnostics {
    @Volatile var appliedEpoch = 0L

    const val REQUEST = "22F085"

    /** Adjacent GM Global B research, not yet qualified on the 2023 Escalade.
     * Retain the exact byte even when its meaning is unknown. Never drive engine
     * state, remote start, fuel accounting or gauge availability from this sample. */
    data class PowerSample(val byte: Int, val at: Long) {
        fun fresh(now: Long) = now-at in 0L..10000L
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

    fun decode(raw: String, at: Long): PowerSample? =
        GmRoute.BODY.data(REQUEST,raw,1)?.singleOrNull()?.let { PowerSample(it,at) }

    // Exclude both automatic and explicit-header imports, including saved Torque suffixes.
    fun retired(id: String): Boolean {
        val code = id.substringBefore(',').trim().lowercase().removePrefix("torque_").removePrefix("0x")
        return code == "22207e" || code == "2220d0"
    }
}
