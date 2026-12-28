package com.aatorque.stats

/** One standard-OBD fuel rate for every native consumer. Independently
 * acquire 015E and standard MAF 0110; average the available valid rates.
 * Gasoline reference constants; real blend and enrichment can differ. */
internal object NativeFuelRate {
    const val MAX = 302.83294272
    const val GASOLINE_AFR = 14.7
    const val GASOLINE_GRAMS_PER_LITER = 745.0
    enum class Source { DIRECT_015E, ESTIMATED_MAF_0110, BLEND }
    data class Sample(val litersPerHour: Double, val at: Long, val source: Source,
        val calculatedAt: Long = at) {
        val gallonsPerHour get() = litersPerHour / 3.785411784
        fun fresh(now: Long) = now-at in 0L..2000L
        val sourceLabel get() = when (source) {
            Source.DIRECT_015E -> "ECU reported · 015E"
            Source.ESTIMATED_MAF_0110 -> "MAF estimate · 0110"
            Source.BLEND -> "Blend"
        }
    }

    /** The newest contributing real token is the effective sample token. No
     * fabricated timestamps, no dry-run zero, and no averaging an expired input. */
    fun combine(direct: Sample?, maf: Sample?, now: Long): Sample? {
        val a = direct?.takeIf { it.source == Source.DIRECT_015E && it.fresh(now) && it.litersPerHour in 0.0..MAX }
        val b = maf?.takeIf { it.source == Source.ESTIMATED_MAF_0110 && it.fresh(now) && it.litersPerHour in 0.0..MAX }
        return when {
            a != null && b != null -> Sample((a.litersPerHour+b.litersPerHour)/2.0,maxOf(a.at,b.at),Source.BLEND)
            else -> a ?: b
        }
    }

    /** Preserve actual acquisition timestamps for freshness and integration.
     * A derived value can legitimately change when one input expires while
     * the other is still valid but cached. Only that recalculation gets a
     * distinct presentation token, not another acquired sample or fuel interval. */
    class Selector {
        private var last: Sample? = null
        fun select(direct: Sample?, maf: Sample?, now: Long): Sample? {
            val next = combine(direct,maf,now)
            val old = last
            val result = when {
                next == null || old == null -> next
                next.at == old.at && next.source == old.source &&
                    next.litersPerHour == old.litersPerHour -> next.copy(calculatedAt=old.calculatedAt)
                next.at <= old.calculatedAt -> next.copy(calculatedAt=now)
                else -> next
            }
            last = result
            return result
        }
    }

    fun direct(rate: Double?, at: Long?): Sample? =
        if (rate != null && rate in 0.0..MAX && at != null)
            Sample(rate,at,Source.DIRECT_015E) else null

    fun estimate(maf: Double?, at: Long?): Sample? {
        if (maf == null || maf !in 0.01..655.35 || at == null) return null
        val liters = maf * 3600.0 / (GASOLINE_AFR * GASOLINE_GRAMS_PER_LITER)
        return liters.takeIf { it in 0.0..MAX }?.let { Sample(it,at,Source.ESTIMATED_MAF_0110) }
    }
}
