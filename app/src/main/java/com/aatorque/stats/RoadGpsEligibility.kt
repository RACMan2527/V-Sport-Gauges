package com.aatorque.stats

/** Projection, charging and screen attachment alone never grant location ownership. */
internal object RoadGpsEligibility {
    fun allowed(ecuConnected: Boolean, foreground: Boolean, precise: Boolean, background: Boolean): Boolean =
        precise && (foreground || (ecuConnected && background))
}
