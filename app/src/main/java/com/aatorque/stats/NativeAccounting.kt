package com.aatorque.stats

/** Qualify session counters, without integrating fuel or writing any totals. */
internal class NativeAccounting {
    data class Counters(val elapsed: Long, val km: Double, val seconds: Double,
        val liters: Double? = null, val mpg: Double? = null, val coveredKm: Double = 0.0,
        val rateAt: Long? = null, val seed: Boolean = false)

    private val ready = mutableListOf<Counters>()
    private val pending = mutableListOf<Counters>()
    private var tail: Counters? = null
    private var lastRate = -1L
    private var lastFrame = -1L
    private var positive = false
    var qualified = false
        private set

    fun gap() {
        for (p in pending) ready.add(Counters(p.elapsed,p.km,p.seconds))
        pending.clear()
        tail?.let { ready.add(it) }
        tail = null
        lastRate = -1L
        positive = false
        qualified = false
    }

    fun observe(c: Counters, flow: Double?) {
        if (c.elapsed <= lastFrame) return
        lastFrame = c.elapsed
        val at = c.rateAt
        if (at == null || c.elapsed-at !in 0L..2000L || flow == null ||
            flow !in 0.0..302.83294272 || c.liters == null || !c.liters.isFinite() || c.liters < 0) {
            gap()
            ready.add(Counters(c.elapsed,c.km,c.seconds))
            return
        }
        if (at == lastRate) {
            tail = Counters(c.elapsed,c.km,c.seconds)
            return
        }
        if (lastRate >= 0 && at-lastRate !in 1L..2000L) gap()
        tail = null
        lastRate = at
        if (qualified) {
            ready.add(c)
            return
        }
        pending.add(c)
        positive = positive || flow > 0.0
        if (pending.size < 3) return
        if (!positive) {
            val p = pending.removeAt(0)
            ready.add(Counters(p.elapsed,p.km,p.seconds))
            return
        }
        qualified = true
        ready.add(pending.first().copy(seed=true))
        ready.addAll(pending.drop(1))
        pending.clear()
    }

    fun drain(finish: Boolean = false): List<Counters> {
        if (finish) gap()
        return ready.toList().also { ready.clear() }
    }
}
