package com.aatorque.stats

/** Torque reports maximum PID reads/sec since adapter connection, not individual
 * transaction latency. Average the reported rates, then invert for equivalent ms/PID.
 * Only valid positive rates contribute; never carry samples across connections. */
internal class TorqueReadSpeedMonitor {
    private data class Sample(val at: Long, val rate: Double)
    private val samples = java.util.ArrayDeque<Sample>()
    fun clear() = samples.clear()
    fun record(now: Long, rate: Double?) {
        prune(now)
        if (rate != null && rate.isFinite() && rate > 0.0) samples.addLast(Sample(now, rate))
    }
    private fun prune(now: Long) {
        while (samples.isNotEmpty() && now - samples.peekFirst().at >= 10_000L) samples.removeFirst()
    }
    fun intervalMs(now: Long): Double? {
        prune(now)
        return if (samples.isEmpty()) null else 1000.0 / samples.map { it.rate }.average()
    }
}
