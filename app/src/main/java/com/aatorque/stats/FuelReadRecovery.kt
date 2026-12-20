package com.aatorque.stats

/** Bounded singleton retry of missing Torque-owned fuel counters, without weakening validation. */
internal class FuelReadRecovery {
    private val lastAttempt = mutableMapOf<String, Long>()
    fun reset() = lastAttempt.clear()
    fun due(pid: String, value: Double, token: Long, now: Long, wall: Long, freshnessMs: Long): Boolean {
        if (pid !in setOf("ff1205,0", "ff1271,0")) return false
        if (usable(value, token, token, wall, freshnessMs) && (pid != "ff1205,0" || value > 0.0)) return false
        val prior = lastAttempt[pid]
        if (prior != null && now >= prior && now - prior < 10_000L) return false
        lastAttempt[pid] = now
        return true
    }
    companion object {
        fun validResponse(value: Double?, before: Long, after: Long, wall: Long): Boolean =
            value != null && value.isFinite() && value >= 0.0 && value < Float.MAX_VALUE.toDouble() &&
                before > 0L && before == after &&
                (after < 1_000_000_000_000L || after <= wall)
        fun usable(value: Double?, before: Long, after: Long, wall: Long, freshnessMs: Long): Boolean =
            validResponse(value, before, after, wall) &&
                (after < 1_000_000_000_000L || wall - after <= freshnessMs)
    }
}
