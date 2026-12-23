package com.aatorque.stats

/** One ECU-session-wide rolling window, independent of dashboard or APL ownership. */
internal class AcquisitionThroughput {
    private data class Read(val at: Long, val owner: String, val count: Int, val ms: Double)
    private val reads = java.util.ArrayDeque<Read>()
    private var started: Long? = null
    private var generation = 0L
    @Synchronized fun session(): Long = generation
    @Synchronized fun connection(connected: Boolean, now: Long, wall: Long) {
        generation++
        reads.clear()
        started = if (connected) now else null
    }
    @Synchronized fun read(now: Long, session: Long, owner: String, count: Int, ms: Double) {
        if (started == null || session != generation || count < 0) return
        reads.addLast(Read(now, owner, count, ms))
        prune(now)
    }
    private fun prune(now: Long) {
        while (reads.isNotEmpty() && now - reads.peekFirst().at >= WINDOW_MS) reads.removeFirst()
    }
    @Synchronized fun summary(now: Long): GaugeRequestDiagnostics.Summary {
        prune(now)
        val elapsed = started?.let { (now - it).coerceIn(0L, WINDOW_MS) } ?: 0L
        if (elapsed < 1000L) return GaugeRequestDiagnostics.Summary(null, null, null)
        val seconds = elapsed / 1000.0
        val count = reads.sumOf { it.count }
        val rate = count / seconds
        // Batch value-IPC latency is counted once per call, not per PID.
        val latency = reads.takeIf { it.isNotEmpty() }?.map { it.ms }?.average()
        return GaugeRequestDiagnostics.Summary(rate, latency, null)
    }
    @Synchronized fun report(now: Long): String {
        val s = summary(now)
        val owners = reads.map { it.owner }.toSortedSet()
        return "windowMs=${started?.let { (now-it).coerceIn(0L, WINDOW_MS) } ?: 0L} readPidPerSec=${s.rate} avgValueIpcMs=${s.responseMs} " +
            owners.joinToString(" ") { owner ->
                "${owner}Reads=${reads.filter { it.owner == owner }.sumOf { it.count }}"
            }
    }
    companion object { private const val WINDOW_MS = 10_000L }
}
