package com.aatorque.stats

import java.util.ArrayDeque

/** A time-weighted fuel economy window over accepted cumulative counters.
 * Not persisted; all access is serialized by FuelTracker.
 */
internal class RollingMpg {
    private data class Sample(val ms: Long, val miles: Double, val gallons: Double)
    private val samples = ArrayDeque<Sample>()
    private val windowMs = 60_000L
    private var lastValue: Double? = null

    fun clear() { samples.clear(); lastValue = null }

    fun add(now: Long, miles: Double, gallons: Double) {
        if (!miles.isFinite() || !gallons.isFinite() || miles < 0.0 || gallons < 0.0) {
            clear()
            return
        }
        val previous = samples.peekLast()
        if (previous != null && (now <= previous.ms ||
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
        val last = samples.peekLast() ?: return lastValue
        val first = samples.peekFirst() ?: return lastValue
        if (now < last.ms || samples.size < 2) return lastValue
        val iterator = samples.iterator()
        iterator.next()
        val next = iterator.next()
        val cutoff = maxOf(first.ms, last.ms - windowMs)
        val fraction = (cutoff - first.ms).toDouble() / (next.ms - first.ms)
        val miles = last.miles - (first.miles + fraction * (next.miles - first.miles))
        val gallons = last.gallons - (first.gallons + fraction * (next.gallons - first.gallons))
        if (miles >= 0.0 && gallons > 0.0) {
            (miles / gallons).takeIf { it.isFinite() }?.let { lastValue = it }
        }
        // A repeated or temporarily unavailable counter is not zero fuel use.
        // Retain the last validated result until new data or an explicit reset.
        return lastValue
    }
}
