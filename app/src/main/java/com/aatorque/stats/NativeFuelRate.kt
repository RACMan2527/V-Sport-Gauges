package com.aatorque.stats

/** One standard-OBD fuel rate for every native consumer. When the ECU does not
 * supply 015E, estimate using the standard MAF 0110, never a GM extended PID.
 * Gasoline reference constants; real blend and enrichment can differ. */
internal object NativeFuelRate {
    const val MAX = 302.83294272
    const val GASOLINE_AFR = 14.7
    const val GASOLINE_GRAMS_PER_LITER = 745.0
    enum class Source { DIRECT_015E, ESTIMATED_MAF_0110 }
    data class Sample(val litersPerHour: Double, val at: Long, val source: Source) {
        val gallonsPerHour get() = litersPerHour / 3.785411784
        fun fresh(now: Long) = now-at in 0L..2000L
        val sourceLabel get() = when (source) {
            Source.DIRECT_015E -> "ECU reported · 015E"
            Source.ESTIMATED_MAF_0110 -> "MAF estimate · 0110"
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
