package com.aatorque.stats

/** Permits a previously accepted counter to be held only across continuous,
 * independently verified stationary observations in the same ECU session. */
internal class StationaryDistanceHold {
    private var session = 0L
    private var anchor: TripSnapshot.Reading? = null
    private var lastObserved = -1L

    fun clear() {
        session = 0L
        anchor = null
        lastObserved = -1L
    }

    /** Returns a held (never newly timestamped) reading, or null. Fresh readings
     * continue through the normal accounting path and merely establish the anchor. */
    fun observe(epoch: Long, now: Long, wall: Long, stationary: Boolean,
                raw: Double?, token: Long, fresh: TripSnapshot.Reading?): TripSnapshot.Reading? {
        if (epoch <= 0L || !stationary) { clear(); return null }
        if (session != epoch || (lastObserved >= 0L && now - lastObserved !in 0L..10_000L)) clear()
        session = epoch
        if (token >= 1_000_000_000_000L && token < epoch) { clear(); return null }
        if (fresh != null) {
            anchor = fresh
            lastObserved = now
            return null
        }
        val prior = anchor ?: return null
        if (prior.token != token || prior.value != raw ||
            !TripSnapshot.validResponse(raw, token, TripSnapshot.maximum("ff1204,0"), wall,
                prior.value, prior.token)) { clear(); return null }
        lastObserved = now
        return prior
    }

    companion object {
        /** Never let a held reading seed a trip or advance distance. */
        fun matchesAccountedMiles(held: TripSnapshot.Reading?, established: Boolean,
                                  resetPending: Boolean, baselineMiles: Double): Boolean =
            held != null && established && !resetPending && baselineMiles.isFinite() &&
                held.value * 0.621371192 == baselineMiles
    }
}
