package com.aatorque.stats

/** One ECU-session-wide rolling window, independent of dashboard or APL ownership. */
internal class AcquisitionThroughput {
    private data class Read(val at: Long, val owner: String, val count: Int, val ms: Double)
    private data class Fresh(val at: Long, val owner: String)
    private val reads = java.util.ArrayDeque<Read>()
    private val fresh = java.util.ArrayDeque<Fresh>()
    private val lastToken = HashMap<String, Long>()
    private var started: Long? = null
    private var epoch = 0L
    private var generation = 0L
    @Synchronized fun session(): Long = generation
    @Synchronized fun connection(connected: Boolean, now: Long, wall: Long) {
        generation++
        reads.clear(); fresh.clear(); lastToken.clear()
        started = if (connected) now else null
        epoch = if (connected) wall else 0L
    }
    @Synchronized fun read(now: Long, session: Long, owner: String, count: Int, ms: Double) {
        if (started == null || session != generation || count <= 0) return
        reads.addLast(Read(now, owner, count, ms))
        prune(now)
    }
    @Synchronized fun observe(now: Long, wall: Long, pid: String, token: Long, qualified: Boolean, owner: String) {
        if (started == null || !qualified || token <= 0L) return
        val id = pid.lowercase(java.util.Locale.US).replace(" ", "")
        val mode = id.substringBefore(',')
        val physical = (mode.length == 2 && mode.toIntOrNull(16) != null) ||
            (mode.length == 4 && mode.startsWith("01") && mode.toIntOrNull(16) != null) ||
            (mode.length == 6 && mode.startsWith("22") && mode.toIntOrNull(16) != null)
        if (!physical) return
        val epochToken = token >= 1_000_000_000_000L
        if (epochToken && (token < epoch || wall - token !in 0L..WINDOW_MS)) return
        val previous = lastToken[id]
        if (previous != null && token <= previous) return
        lastToken[id] = token
        // An opaque initial token only establishes a baseline.
        if (previous == null && !epochToken) return
        fresh.addLast(Fresh(now, owner))
        prune(now)
    }
    private fun prune(now: Long) {
        while (reads.isNotEmpty() && now - reads.peekFirst().at >= WINDOW_MS) reads.removeFirst()
        while (fresh.isNotEmpty() && now - fresh.peekFirst().at >= WINDOW_MS) fresh.removeFirst()
    }
    @Synchronized fun summary(now: Long): GaugeRequestDiagnostics.Summary {
        prune(now)
        val elapsed = started?.let { (now - it).coerceIn(0L, WINDOW_MS) } ?: 0L
        if (elapsed < 1000L) return GaugeRequestDiagnostics.Summary(null, null, null)
        val seconds = elapsed / 1000.0
        val count = reads.sumOf { it.count }
        val rate = count / seconds
        val newRate = fresh.size / seconds
        // Batch value-IPC latency is counted once per call, not per PID.
        val latency = reads.takeIf { it.isNotEmpty() }?.map { it.ms }?.average()
        return GaugeRequestDiagnostics.Summary(rate, latency, if (newRate > 0) 1000.0 / newRate else null, newRate)
    }
    @Synchronized fun report(now: Long): String {
        val s = summary(now)
        val owners = (reads.map { it.owner } + fresh.map { it.owner }).toSortedSet()
        return "windowMs=${started?.let { (now-it).coerceIn(0L, WINDOW_MS) } ?: 0L} readPidPerSec=${s.rate} freshPidPerSec=${s.freshRate} avgValueIpcMs=${s.responseMs} " +
            owners.joinToString(" ") { owner ->
                "${owner}Reads=${reads.filter { it.owner == owner }.sumOf { it.count }} ${owner}Fresh=${fresh.count { it.owner == owner }}"
            }
    }
    companion object { private const val WINDOW_MS = 10_000L }
}
