package com.aatorque.stats

/** Low-rate Native GM ignition-state evidence. Values remain raw until validated. */
internal object IgnitionDiagnostics {
    @Volatile var appliedEpoch = 0L

    data class State(val powerMode: Int?, val input: Int?, val sampledAt: Long?) {
        fun fresh(now: Long) = sampledAt != null && now - sampledAt in 0L..2500L
        fun label(now: Long): String {
            if (!fresh(now)) return "—"
            val mode = when (powerMode) {
                0 -> "OFF"
                1 -> "ACC"
                2 -> "RUN"
                else -> powerMode?.let { "0x%02X".format(it) } ?: "—"
            }
            val inputLabel = when (input) {
                0 -> "OFF"
                1 -> "ON"
                else -> input?.let { "0x%02X".format(it) } ?: "—"
            }
            return "$mode / $inputLabel"
        }
    }

    fun from(frame: ObdFrame, now: Long): State =
        State(frame.ignitionPowerMode, frame.ignitionInput, frame.ignitionSampledAt)

    fun describe(frame: ObdFrame?, now: Long): String =
        frame?.let { from(it, now).label(now) } ?: "—"

    // Exclude both automatic and explicit-header imports, including saved Torque suffixes.
    fun retired(id: String): Boolean {
        val code = id.substringBefore(',').trim().lowercase().removePrefix("torque_").removePrefix("0x")
        return code == "22207e" || code == "2220d0"
    }
}
