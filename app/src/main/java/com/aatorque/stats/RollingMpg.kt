package com.aatorque.stats

import java.util.ArrayDeque

/** Rolling distance / cumulative fuel, independent of persisted trip accounting.
 * All access is serialized by FuelTracker. */
internal class RollingMpg(smoothDisplay: Boolean = false) {
    private val displayWindow = if (smoothDisplay) Mpg60Window() else null
    private data class Sample(val ms: Long, val miles: Double, val gallons: Double,
                              val stationary: Boolean)
    private val samples = ArrayDeque<Sample>()
    private val windowMs = 60_000L
    private val maxGapMs = 10_000L
    private var lastRawMiles: Double? = null
    private var freshDistanceSeen = false
    private var available = false

    fun clear() {
        samples.clear()
        displayWindow?.clear()
        lastRawMiles = null
        freshDistanceSeen = false
        available = false
    }

    fun unavailable() { available = false }

    // A stationary, unchanged distance counter is usable even if its token
    // stops advancing. Fuel must still pass its normal freshness validation.
    fun observe(now: Long, rawMiles: Double?, distanceFresh: Boolean, gallons: Double?,
                stationary: Boolean, tripSeconds: Double? = null) {
        if (rawMiles == null || !rawMiles.isFinite() || rawMiles < 0.0 ||
            gallons == null || !gallons.isFinite() || gallons < 0.0) {
            unavailable()
            return
        }
        val previous = samples.peekLast()
        if (previous != null && (now <= previous.ms || now - previous.ms > maxGapMs ||
                    gallons < previous.gallons)) clear()
        val last = samples.peekLast()
        val rawBefore = lastRawMiles
        if (!distanceFresh && (!stationary || (rawBefore != null && rawMiles != rawBefore))) {
            unavailable()
            return
        }

        val elapsed = last?.let { (now - it.ms) / 1000.0 } ?: 0.0
        if (last != null && gallons - last.gallons > 80.0 * (elapsed + 5.0) / 3600.0 + 0.005) {
            unavailable()
            return
        }
        var increment = if (rawBefore == null) 0.0 else rawMiles - rawBefore
        if (increment < 0.0) {
            // Torque may retain the previous trip distance until first movement,
            // even though fresh fuel is already accumulating during startup idle.
            // A fresh short new-trip counter can replace that provisional anchor.
            val startupReset = !freshDistanceSeen && distanceFresh && tripSeconds != null &&
                tripSeconds in 0.0..10.0 && rawMiles <= 180.0 * (tripSeconds + 5.0) / 3600.0
            if (startupReset) increment = rawMiles
            else { clear(); increment = 0.0 }
        }
        if (increment > 180.0 * (elapsed + 5.0) / 3600.0) {
            unavailable()
            return
        }

        // Confirmed zero speed ends the previous driving window. Keep only
        // the latest qualified stationary distance/fuel anchor so the first
        // moving sample can calculate MPG without pre-stop or idle history.
        if (stationary) {
            samples.clear()
            increment = 0.0
        }
        val anchor = samples.peekLast()
        // Keep the native trip output on its original measured-only window.
        // Only the display owns the independent 100 ms rolling projection.
        if (anchor == null) displayWindow?.seed(now)
        else displayWindow?.observe(now, increment, gallons - anchor.gallons)
        val miles = (anchor?.miles ?: 0.0) + increment
        samples.addLast(Sample(now, miles, gallons, stationary))
        lastRawMiles = rawMiles
        freshDistanceSeen = freshDistanceSeen || distanceFresh
        available = true
        val cutoff = now - windowMs
        while (samples.size > 1) {
            val iterator = samples.iterator()
            iterator.next()
            if (iterator.next().ms > cutoff) break
            samples.removeFirst()
        }
    }

    fun value(now: Long): Double? {
        if (!available) return null
        val last = samples.peekLast() ?: return null
        val first = samples.peekFirst() ?: return null
        if (now - last.ms !in 0L..maxGapMs) return null
        if (samples.size == 1) return if (last.stationary) 0.0 else null
        if (displayWindow != null) return displayWindow.value(now)
        val iterator = samples.iterator()
        iterator.next()
        val next = iterator.next()
        val cutoff = maxOf(first.ms, last.ms - windowMs)
        val fraction = (cutoff - first.ms).toDouble() / (next.ms - first.ms)
        val miles = last.miles - (first.miles + fraction * (next.miles - first.miles))
        val gallons = last.gallons - (first.gallons + fraction * (next.gallons - first.gallons))
        if (miles < 0.0 || gallons < 0.0) return null
        if (gallons == 0.0) return if (miles == 0.0 && last.stationary) 0.0 else null
        return (miles / gallons).takeIf { it.isFinite() }
    }
}
