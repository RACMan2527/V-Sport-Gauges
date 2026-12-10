package com.aatorque.stats

/** Passive per-task cadence measurement. No worker, Torque calls or scheduling changes. */
internal class PollingPerformanceMonitor {
    enum class Mode { HIDDEN, BLUE, YELLOW, RED }
    data class Snapshot(val percent: Double? = null, val mode: Mode = Mode.HIDDEN,
        val changedAt: Long = 0L, val actualMs: Double = 0.0, val expectedMs: Double = 0.0,
        val workMs: Double = 0.0, val schedulerMs: Double = 0.0, val slots: Int = 0,
        val responseMs: Double? = null, val rate: Double = 0.0)
    private data class Sample(val at: Long, val actual: Long, val expected: Double,
        val work: Long, val scheduler: Long, val response: Long?)
    private class Slot {
        var start = -1L
        var end = -1L
        val samples = java.util.ArrayDeque<Sample>()
    }
    private val slots = HashMap<Int, Slot>()
    private var started = -1L
    private var lastEvaluation = -1L
    private var candidate = Mode.HIDDEN
    private var candidateAt = -1L
    private var current = Snapshot()
    private var generation = 0L

    @Synchronized fun reset() {
        generation++
        slots.clear()
        started = -1L
        lastEvaluation = -1L
        candidate = Mode.HIDDEN
        candidateAt = -1L
        current = Snapshot()
    }
    @Synchronized fun generation(): Long = generation
    @Synchronized fun snapshot(): Snapshot = current
    @Synchronized fun skip(epoch: Long, slot: Int) {
        if (epoch != generation) return
        slots.remove(slot)
        if (slots.isEmpty() && started >= 0) reset()
    }

    /** Compare measured start-to-start cadence with the configured polling target.
     * Fixed-delay task execution and scheduler overhead both count against that
     * target. No learned baseline or automatic normalization. */
    @Synchronized fun record(epoch: Long, slot: Int, start: Long, end: Long, period: Long,
        response: Long?, connected: Boolean): Snapshot? {
        if (epoch != generation) return null
        if (!connected) {
            if (started >= 0) reset()
            return null
        }
        if (started < 0) started = start
        val s = slots.getOrPut(slot) { Slot() }
        if (s.start >= 0 && start <= s.start) return null
        val work = (end - start).coerceAtLeast(0L)
        if (s.start >= 0 && s.end >= s.start) {
            val actual = start - s.start
            val expected = period.toDouble()
            val scheduler = (start - s.end - period).coerceAtLeast(0L)
            s.samples.addLast(Sample(start, actual, expected, work, scheduler, response))
        }
        s.start = start
        s.end = end
        if (end - started < 30_000L || (lastEvaluation >= 0 && end - lastEvaluation < 1000L)) return null
        lastEvaluation = end
        val cutoff = end - 30_000L
        val samples = slots.values.flatMap { state ->
            while (state.samples.isNotEmpty() && state.samples.peekFirst().at < cutoff) state.samples.removeFirst()
            state.samples.toList()
        }
        if (samples.isEmpty()) return null
        val actual = samples.map { it.actual }.average()
        val expected = samples.map { it.expected }.average()
        val percent = expected / actual * 100.0
        val next = mode(percent)
        if (next != candidate) { candidate = next; candidateAt = end }
        val confirmed = if (candidateAt >= 0 && end - candidateAt >= 3000L) candidate else current.mode
        val changed = confirmed != current.mode
        val responses = samples.mapNotNull { it.response }
        current = Snapshot(percent, confirmed, if (changed) end else current.changedAt,
            actual, expected, samples.map { it.work }.average(),
            samples.map { it.scheduler }.average(), slots.size,
            responses.takeIf { it.isNotEmpty() }?.average(), samples.size / 30.0)
        return if (changed) current else null
    }

    companion object {
        fun mode(percent: Double): Mode = when {
            percent >= 90.0 -> Mode.HIDDEN
            percent <= 60.0 -> Mode.RED
            percent <= 80.0 -> Mode.YELLOW
            else -> Mode.BLUE
        }
    }
}
