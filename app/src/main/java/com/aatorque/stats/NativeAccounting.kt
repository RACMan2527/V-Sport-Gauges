package com.aatorque.stats

/** Single producer on the OBD worker. Each accepted interval leaves this queue once. */
internal class NativeAccounting {
    data class Delta(val from: Long, val to: Long, val miles: Double = 0.0,
                     val seconds: Double = 0.0, val gallons: Double = 0.0,
                     val mpgMiles: Double = 0.0, val fuelMs: Long = 0) {
        fun after(cutoff: Long): Delta {
            val f = ((to - maxOf(from,cutoff)).coerceAtLeast(0L)).toDouble() / (to-from)
            return copy(miles=miles*f,seconds=seconds*f,gallons=gallons*f,
                mpgMiles=mpgMiles*f,fuelMs=(fuelMs*f).toLong())
        }
    }

    private val ready = mutableListOf<Delta>()
    private val pending = mutableListOf<Delta>()
    private var last = -1L
    private var previousRate = 0.0
    private var positive = false
    var qualified = false
        private set

    fun gap() {
        last = -1L
        positive = false
        qualified = false
        pending.clear()
    }

    fun distance(from: Long, to: Long, km: Double) {
        if (to-from in 1L..2000L && km.isFinite() && km >= 0.0)
            ready.add(Delta(from,to,km/1.609344,(to-from)/1000.0))
    }

    fun fuel(at: Long, rate: Double, coveredKm: Double) {
        if (rate !in 0.0..302.83294272 || at < 0 || !coveredKm.isFinite() || coveredKm < 0) {
            gap()
            return
        }
        if (at == last) return
        if (last >= 0 && at-last !in 1L..2000L) gap()
        if (last >= 0) {
            val dt = at-last
            val delta = Delta(last,at,gallons=(rate+previousRate)*0.5*dt/3600000.0/3.785411784,
                mpgMiles=coveredKm/1.609344,fuelMs=dt)
            if (qualified) ready.add(delta) else {
                pending.add(delta)
                if (pending.size > 2) pending.removeAt(0)
                if (pending.size == 2 && (positive || rate > 0.0)) {
                    qualified = true
                    ready.addAll(pending)
                    pending.clear()
                }
            }
        }
        positive = positive || rate > 0.0
        previousRate = rate
        last = at
    }

    fun drain(): List<Delta> = ready.toList().also { ready.clear() }
}
