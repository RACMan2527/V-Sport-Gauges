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

    fun ready(key: String, now: Long) = now >= (due[key] ?: Long.MIN_VALUE)

    fun next(keys: Collection<String>, now: Long): String? {
        val waiting = keys.filter { ready(it,now) }
        if (waiting.size > 1) deferred += waiting.size - 1
        return waiting.minByOrNull { due[it] ?: Long.MIN_VALUE }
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
