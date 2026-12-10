package com.aatorque.stats

/** Read-only diagnostics for existing gauge API calls. Time is supplied by callers
 * so the rolling window is testable without Android clocks. */
internal class GaugeRequestDiagnostics {
    data class Observation(val at: Long, val pid: String, val responseMs: Double,
        val successful: Boolean, val sourceToken: Long?)
    data class Window(val observations: List<Observation>, val elapsedMs: Long)
    data class Summary(val rate: Double?, val responseMs: Double?, val sourceIntervalMs: Double?, val freshRate: Double? = null)
    private val observations = java.util.ArrayDeque<Observation>()
    private var startedAt: Long? = null

    @Synchronized fun clear() {
        observations.clear()
        startedAt = null
    }

    @Synchronized fun record(now: Long, wall: Long, pid: String, responseMs: Double,
        successful: Boolean, sourceToken: Long?, qualified: Boolean) {
        if (startedAt == null) startedAt = now
        // Torque-generated trip/GPS/calculated custom PIDs are not direct ECU
        // sources. Include standard OBD and GM Mode 22 PIDs only in this metric.
        val mode = pid.substringBefore(',').lowercase(java.util.Locale.US)
        val obdSource = (mode.length == 2 && mode.toIntOrNull(16) != null &&
            mode.toInt(16) in 0..0xff) || (mode.length == 6 && mode.startsWith("22"))
        val token = sourceToken?.takeIf {
            successful && qualified && obdSource && it >= 1_000_000_000_000L && wall - it in 0L..WINDOW_MS
        }
        observations.addLast(Observation(now, pid, responseMs, successful, token))
        prune(now)
    }

    private fun prune(now: Long) {
        while (observations.isNotEmpty() && now - observations.peekFirst().at > WINDOW_MS)
            observations.removeFirst()
    }

    @Synchronized fun window(now: Long): Window {
        prune(now)
        return Window(observations.toList(),
            startedAt?.let { (now - it).coerceIn(0L, WINDOW_MS) } ?: 0L)
    }

    companion object {
        private const val WINDOW_MS = 10_000L
        fun combine(windows: List<Window>): Summary {
            val qualified = windows.filter { it.elapsedMs >= 250L }
            val rate = qualified.takeIf { it.isNotEmpty() }?.sumOf { w ->
                w.observations.count { it.successful } * 1000.0 / w.elapsedMs
            }
            val samples = qualified.flatMap { it.observations }.filter { it.successful }
            val latency = samples.takeIf { it.isNotEmpty() }?.map { it.responseMs }?.average()
            // Merge observed physical source timestamps across owners and PIDs.
            // Count a PID/token pair once, including simultaneous different PIDs.
            // This is observed delivery throughput, not ECU transaction latency.
            val fresh = samples.filter { it.sourceToken != null }
                .distinctBy { it.pid to it.sourceToken }
            val tokens = fresh.mapNotNull { it.sourceToken }.sorted()
            val span = if (tokens.size >= 2) tokens.last() - tokens.first() else 0L
            val interval = if (span > 0L && span <= WINDOW_MS) span.toDouble() / (tokens.size - 1) else null
            val freshRate = interval?.let { 1000.0 / it }
            return Summary(rate, latency, interval, freshRate)
        }
    }
}
