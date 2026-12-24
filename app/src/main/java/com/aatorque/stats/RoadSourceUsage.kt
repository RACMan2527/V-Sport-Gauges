package com.aatorque.stats

/** One sample per completed qualified fix that actually supplies a fresh limit.
 * Unknown, retained and not-yet-confirmed readings do not inflate the denominator. */
internal class RoadSourceUsage {
    enum class Kind { AGREED, OSM, STATE, ASSUMED }
    data class Snapshot(val agreed: Long = 0, val osm: Long = 0, val state: Long = 0, val assumed: Long = 0) {
        val counts: List<Long> get() = listOf(agreed, osm, state, assumed)
        val total: Long get() = agreed + osm + state + assumed
        val agreementPercent: Double? get() = if (total == 0L) null else 100.0 * agreed / total
    }
    private val counts = LongArray(Kind.values().size)
    private var lastFix = -1L

    fun record(fix: Long, kind: Kind) {
        if (fix <= lastFix) return
        lastFix = fix
        counts[kind.ordinal]++
    }

    fun snapshot() = Snapshot(counts[0], counts[1], counts[2], counts[3])

    fun reset() {
        counts.fill(0)
        lastFix = -1L
    }

    companion object {
        fun classify(assumed: Boolean, agreed: Boolean, osm: Boolean): Kind = when {
            assumed -> Kind.ASSUMED
            agreed -> Kind.AGREED
            osm -> Kind.OSM
            else -> Kind.STATE
        }
    }
}
