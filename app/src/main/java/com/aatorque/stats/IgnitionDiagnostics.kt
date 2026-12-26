package com.aatorque.stats

/** Remote-start evidence comes from the fuel tracker. No ignition PID reader. */
internal object IgnitionDiagnostics {
    @Volatile var appliedEpoch = 0L

    // Exclude both automatic and explicit-header imports, including saved Torque suffixes.
    fun retired(id: String): Boolean {
        val code = id.substringBefore(',').trim().lowercase().removePrefix("torque_").removePrefix("0x")
        return code == "22207e" || code == "2220d0"
    }
}
