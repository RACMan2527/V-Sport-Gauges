package com.aatorque.stats

import java.util.ArrayDeque

/** A time-weighted fuel economy window over accepted cumulative counters.
 * Not persisted; all access is serialized by FuelTracker.
 */
internal class RollingMpg {
    private data class Sample(val ms: Long, val miles: Double, val gallons: Double)
    private val samples = ArrayDeque<Sample>()
    private val windowMs = 60_000L
    private val maxGapMs = 10_000L

    fun clear() = samples.clear()

    fun add(now: Long, miles: Double, gallons: Double) {
        if (!miles.isFinite() || !gallons.isFinite() || miles < 0.0 || gallons < 0.0) {
            clear()
            return
        }
        val previous = samples.peekLast()
        if (previous != null && (now <= previous.ms || now - previous.ms > maxGapMs ||
                    miles < previous.miles || gallons < previous.gallons)) clear()
        samples.addLast(Sample(now, miles, gallons))
        val cutoff = now - windowMs
        while (samples.size > 1) {
            val iterator = samples.iterator()
            iterator.next()
            if (iterator.next().ms > cutoff) break
            samples.removeFirst()
        }
    }

    fun value(now: Long): Double? {
        val last = samples.peekLast() ?: return null
        val first = samples.peekFirst() ?: return null
        if (now - last.ms !in 0L..maxGapMs || last.ms - first.ms < windowMs) return null
        val iterator = samples.iterator()
        iterator.next()
        val next = iterator.next()
        val cutoff = last.ms - windowMs
        val fraction = (cutoff - first.ms).toDouble() / (next.ms - first.ms)
        val miles = last.miles - (first.miles + fraction * (next.miles - first.miles))
        val gallons = last.gallons - (first.gallons + fraction * (next.gallons - first.gallons))
        if (miles < 0.0 || gallons <= 0.0) return null
        return (miles / gallons).takeIf { it.isFinite() }
    }
}
