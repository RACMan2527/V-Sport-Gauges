package com.aatorque.stats

/** Display-only comparison of independently acquired native fuel streams.
 * All rates are L/h. This window is never used for trip or fuel accounting. */
internal class NativeFuelComparison {
    data class Reading(val average: Double, val delta: Double?)
    private val ecu = ArrayList<NativeFuelRate.Sample>()
    private val maf = ArrayList<NativeFuelRate.Sample>()
    private var delta: Double? = null

    private fun valid(sample: NativeFuelRate.Sample?, now: Long, direct: Boolean) =
        sample?.takeIf { it.fresh(now) && it.litersPerHour in 0.0..NativeFuelRate.MAX &&
            (if (direct) NativeFuelRate.isDirect(it.source)
             else it.source == NativeFuelRate.Source.ESTIMATED_MAF_0110) }

    fun clear() { ecu.clear(); maf.clear(); delta = null }

    private fun discontinuity(history: List<NativeFuelRate.Sample>, next: NativeFuelRate.Sample): Boolean =
        history.lastOrNull()?.let { next.source != it.source || next.at-it.at !in 0L..2000L } == true

    private fun append(history: MutableList<NativeFuelRate.Sample>, next: NativeFuelRate.Sample): Boolean {
        if (history.lastOrNull()?.at == next.at) return false
        history.add(next)
        return true
    }

    fun observe(direct: NativeFuelRate.Sample?, estimated: NativeFuelRate.Sample?, now: Long) {
        val a = valid(direct,now,true)
        val b = valid(estimated,now,false)
        if (a == null || b == null) { clear(); return }
        if (discontinuity(ecu,a) || discontinuity(maf,b)) clear()
        val aChanged = append(ecu,a)
        val bChanged = append(maf,b)
        if (!aChanged && !bChanged) return

        // Use the same three seconds ending at the older latest acquisition.
        // Interpolate only between observed endpoints, never extrapolate.
        val end = minOf(ecu.last().at,maf.last().at)
        val start = end-3000L
        for (history in listOf(ecu,maf)) {
            while (history.size > 2 && history[1].at <= start) history.removeAt(0)
        }
        val directIntegral = integrate(ecu,start,end)
        val mafIntegral = integrate(maf,start,end)
        delta = if (directIntegral != null && mafIntegral != null)
            (directIntegral-mafIntegral)/3000.0 else null
    }

    private fun integrate(history: List<NativeFuelRate.Sample>, start: Long, end: Long): Double? {
        if (history.size < 2 || history.first().at > start || history.last().at < end) return null
        var integral = 0.0
        var covered = 0L
        for (i in 1 until history.size) {
            val a = history[i-1]
            val b = history[i]
            val left = maxOf(start,a.at)
            val right = minOf(end,b.at)
            if (right <= left) continue
            val dt = b.at-a.at
            if (dt !in 1L..2000L) return null
            val slope = (b.litersPerHour-a.litersPerHour)/dt
            val l = a.litersPerHour+slope*(left-a.at)
            val r = a.litersPerHour+slope*(right-a.at)
            integral += (l+r)*0.5*(right-left)
            covered += right-left
        }
        return integral.takeIf { covered == end-start }
    }

    fun snapshot(now: Long): Reading? {
        val a = valid(ecu.lastOrNull(),now,true) ?: return null
        val b = valid(maf.lastOrNull(),now,false) ?: return null
        return Reading((a.litersPerHour+b.litersPerHour)/2.0,delta)
    }
}
