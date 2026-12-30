package com.aatorque.stats

/** One connection, one worker. Fast channels and calculation groups bypass the slow queue. */
internal class NativeSchedule {
    data class Sample(val value: Double, val at: Long)
    private val last = mutableMapOf<String,Sample>()
    private val due = mutableMapOf<String,Long>()
    private val misses = mutableMapOf<String,Int>()
    var deferred = 0L
        private set
    var expired = 0L
        private set
    private val expiredKeys = mutableSetOf<String>()
    var reused = 0L
        private set

    fun retain(keys: Set<String>) {
        last.keys.retainAll(keys)
        due.keys.retainAll(keys)
        misses.keys.retainAll(keys)
        expiredKeys.retainAll(keys)
    }

    // Promotion never cancels failure backoff or refreshes a sample timestamp.
    fun promote(keys: Set<String>, now: Long) {
        for (key in keys) if (key !in misses) due[key] = now
    }

    fun ready(key: String, now: Long) = now >= (due[key] ?: Long.MIN_VALUE)

    fun next(keys: Collection<String>, now: Long): String? = dueReads(keys,now,1).firstOrNull()

    // Target a sweep in two frames at the measured ~0.5 s/frame. Never issue an
    // early request, change retry backoff, or extend the validity of a sample.
    fun slowReads(keys: Collection<String>, now: Long): List<String> =
        dueReads(keys,now,((keys.size + 1) / 2).coerceIn(1,4))

    private fun dueReads(keys: Collection<String>, now: Long, slots: Int): List<String> {
        val waiting = keys.distinct().filter { ready(it,now) }
        deferred += (waiting.size - slots).coerceAtLeast(0)
        return waiting.sortedBy { last[it]?.at ?: Long.MIN_VALUE }.take(slots)
    }

    // Interleaving can lengthen a complete round. Pull forward any previously
    // delivered slow sensor that would risk crossing the two-second validity limit.
    fun protect(keys: Collection<String>, now: Long, horizon: Long,
                priority: Set<String> = emptySet()): List<String> {
        val normal = slowReads(keys,now)
        val first = keys.filter { it in priority && ready(it,now) }
        val urgent = keys.distinct().filter { key ->
            val stamp = last[key]?.at ?: return@filter false
            key !in misses && now-stamp >= 2000L-horizon.coerceIn(0L,1100L)
        }
        for (key in urgent) due[key]=now
        return (urgent.sortedBy { last[it]?.at } + first + normal).distinct()
    }

    fun record(key: String, value: Double?, at: Long, period: Long, priority: Boolean = false) {
        if (value == null) {
            // A failed acquisition does not invalidate an already valid source token.
            val failures = ((misses[key] ?: 0)+1).coerceAtMost(6)
            misses[key] = failures
            due[key] = at + if (priority || failures < 3) period else maxOf(period,1000L shl (failures-3))
        } else {
            misses.remove(key)
            expiredKeys.remove(key)
            last[key] = Sample(value,at)
            due[key] = at + period
        }
    }

    fun unavailableReason(key: String, now: Long): String = when {
        last[key]?.let { now-it.at > 2000L } == true ->
            if ((misses[key] ?: 0) > 0) "expired_after_request_failure" else "expired_awaiting_schedule"
        (misses[key] ?: 0) > 0 -> "request_failure"
        last[key] == null -> "awaiting_first_sample"
        else -> "invalid_fuel_value"
    }

    // Diagnostics must not increment the application's reuse or expiry counters.
    fun peek(key: String, now: Long) = last[key]?.takeIf { now-it.at in 0L..2000L }

    fun sample(key: String, now: Long): Sample? {
        val s = last[key] ?: return null
        if (now-s.at !in 0L..2000L) {
            if (expiredKeys.add(key)) expired++
            return null
        }
        if (s.at != now) reused++
        return s
    }
}
