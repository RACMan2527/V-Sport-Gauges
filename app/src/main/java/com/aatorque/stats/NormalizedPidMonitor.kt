package com.aatorque.stats

/** Passive, session-wide diagnostics for every Torque value request. Unique PID
 * identity includes the complete Torque ID, not a gauge name or consumer.
 * No IPC, disk I/O or scheduling is performed here. */
internal class NormalizedPidMonitor {
    data class Pid(val id: String, val referenceMs: Double?, val freshMs: Double?,
        val efficiency: Double?, val fresh: Double?, val cached: Double?, val bad: Double?,
        val actualMs: Double?, val delayMs: Double?, val attempts: Int,
        val badForMs: Long, val gauge: Boolean, val periodic: Boolean)
    data class Snapshot(val active: Int = 0, val readsPerSec: Double? = null,
        val efficiency: Double? = null, val fresh: Double? = null, val cached: Double? = null,
        val bad: Double? = null, val fastest: Pid? = null, val intervalScored: Int = 0,
        val qualityScored: Int = 0, val periodic: Int = 0, val rows: List<Pid> = emptyList(),
        val mode: PollingPerformanceMonitor.Mode = PollingPerformanceMonitor.Mode.HIDDEN,
        val changedAt: Long = 0L, val pollingEfficiency: Double? = null,
        val pollingMode: PollingPerformanceMonitor.Mode = PollingPerformanceMonitor.Mode.HIDDEN,
        val pollingChangedAt: Long = 0L, val deliveryReason: String = "inactive",
        val pollingReason: String = "inactive", val deliveryDurationMs: Long = 0L,
        val pollingDurationMs: Long = 0L)
    private data class Request(val at: Long, val owner: String)
    private data class Evidence(val at: Long, val sourceAt: Long?, val usable: Boolean,
        val maxAge: Long, val newToken: Boolean)
    private data class Delta(val at: Long, val interval: Long)
    private data class Timing(val at: Long, val actual: Long, val delay: Long)
    private class Slot(var prior: Long = -1L) { val timings = java.util.ArrayDeque<Timing>() }
    private class State {
        val requests = java.util.ArrayDeque<Request>()
        val evidence = java.util.ArrayDeque<Evidence>()
        val updates = java.util.ArrayDeque<Long>()
        val deltas = java.util.ArrayDeque<Delta>()
        val slots = HashMap<String, Slot>()
        var token = 0L
        var sourceAt = 0L
        var lastUpdate = -1L
        var lastFreshToken = 0L
        var first = -1L
        var lastRequest = -1L
        var reference: Double? = null
        var ageBudget: Double? = null
        var lastCalibrationAt = -1L
        var candidateReference: Double? = null
        var consistentWindows = 0
        var badSince: Long? = null
    }
    private val states = LinkedHashMap<String, State>()
    private var generation = -1L
    private var epoch = 0L
    private var started = -1L
    private var running = false
    private var required = emptySet<String>()
    private var requiredSince = -1L
    private var evaluated = -1L
    private var candidate = PollingPerformanceMonitor.Mode.HIDDEN
    private var candidateAt = -1L
    private var pollingCandidate = PollingPerformanceMonitor.Mode.HIDDEN
    private var pollingCandidateAt = -1L
    @Volatile private var current = Snapshot()
    fun latest(): Snapshot = current
    private fun key(pid: String) = pid.lowercase(java.util.Locale.US).replace(" ", "")
    private fun gauge(owner: String) = owner == "foreground" || owner == "background"
    private fun conditional(owner: String) = owner == "minimum" || owner == "engine_runtime" ||
        owner == "runtime_diagnostic"
    @Synchronized fun reset(session: Long, connected: Boolean, now: Long, wall: Long) {
        generation = session; epoch = wall; started = if (connected) now else -1L
        states.clear(); running = false; required = emptySet(); requiredSince = -1L
        resetEvaluation()
    }
    private fun resetEvaluation() {
        evaluated = -1L; candidateAt = -1L; candidate = PollingPerformanceMonitor.Mode.HIDDEN
        pollingCandidate = PollingPerformanceMonitor.Mode.HIDDEN; pollingCandidateAt = -1L
        current = Snapshot()
    }
    private fun clearWindows(now: Long, relearn: Boolean = false) {
        for (s in states.values) {
            s.requests.clear(); s.evidence.clear(); s.updates.clear(); s.deltas.clear()
            s.slots.clear(); s.first = now; s.lastRequest = -1L; s.lastUpdate = -1L
            s.lastFreshToken = 0L
            s.badSince = null
            s.lastCalibrationAt = -1L; s.candidateReference = null; s.consistentWindows = 0
            if (relearn) { s.reference = null; s.ageBudget = null }
        }
        if (started >= 0L) started = now
        resetEvaluation()
    }
    @Synchronized fun operating(now: Long, engineRunning: Boolean, expected: Set<String>) {
        if (started < 0L) return
        if (engineRunning != running) {
            running = engineRunning
            clearWindows(now, relearn = true)
        }
        val next = if (running) expected.mapTo(HashSet<String>()) { key(it) } else emptySet()
        if (next != required) { required = next; requiredSince = now; evaluated = -1L }
        required.forEach { pid -> states.getOrPut(pid) { State().apply { first = now } } }
    }
    @Synchronized fun settingChanged(now: Long) {
        // A different sampling cadence changes which Torque updates can be captured.
        // Never carry an optimistic reference learned under the previous setting.
        clearWindows(now, relearn = true); requiredSince = now
    }
    @Synchronized fun request(session: Long, ids: Array<String>, owner: String, now: Long) {
        if (session != generation || started < 0L) return
        for (pid in ids) {
            val s = states.getOrPut(key(pid)) { State() }
            if (s.first < 0L || s.lastRequest >= 0L && now-s.lastRequest > WINDOW) {
                s.first = now; s.evidence.clear(); s.updates.clear(); s.deltas.clear()
                s.lastUpdate = -1L; s.lastFreshToken = 0L; s.badSince = null
                s.lastCalibrationAt = -1L; s.candidateReference = null; s.consistentWindows = 0
            }
            s.lastRequest = now
            s.requests.addLast(Request(now, owner))
            while (s.requests.isNotEmpty() && now-s.requests.peekFirst().at > WINDOW)
                s.requests.removeFirst()
        }
    }
    @Synchronized fun observe(session: Long, pid: String, token: Long, qualified: Boolean,
                              now: Long, wall: Long, maxAge: Long) {
        if (session != generation || started < 0L) return
        val s = states[key(pid)] ?: return
        val absolute = token >= 1_000_000_000_000L
        // Ignore a late, older *valid* reply from a concurrent producer.
        if (qualified && token > 0L && token < s.token) return
        val usable = qualified && token > 0L && (!absolute || token in epoch..wall)
        var fresh = false
        if (usable) {
            if (token != s.token) {
                val age = if (absolute) wall-token else 0L
                // Torque's epoch-millisecond source timestamps, unlike arrival
                // times, are unaffected by polling phase, cache hits and thread jitter.
                // Non-time tokens identify samples but are not duration measurements.
                val priorAbsolute = s.lastFreshToken >= 1_000_000_000_000L
                val delta = when {
                    s.lastUpdate < 0L || s.lastFreshToken == 0L -> 0L
                    absolute && priorAbsolute -> token - s.lastFreshToken
                    !absolute && !priorAbsolute -> now - s.lastUpdate
                    else -> 0L
                }
                if (age <= maxAge) {
                    fresh = true
                    s.updates.addLast(now)
                    if (delta in 1L..WINDOW && s.badSince == null && running)
                        s.deltas.addLast(Delta(now,delta))
                    s.lastUpdate = now
                    s.lastFreshToken = token
                }
                s.token = token; s.sourceAt = now-age
            }
            if (absolute) s.sourceAt = now-(wall-token)
            if (now-s.sourceAt <= maxAge) s.badSince = null
            else if (s.badSince == null) s.badSince = now
        } else if (s.badSince == null) s.badSince = now
        s.evidence.addLast(Evidence(now, if (usable) s.sourceAt else null, usable, maxAge, fresh))
        prune(s, now)
    }
    @Synchronized fun task(session: Long, pid: String, slotId: String, start: Long, delay: Long) {
        if (session != generation || started < 0L || start < started) return
        val s = states[key(pid)] ?: return
        val slot = s.slots.getOrPut(slotId) { Slot() }
        if (slot.prior >= 0L && start > slot.prior && start-slot.prior <= WINDOW)
            slot.timings.addLast(Timing(start,start-slot.prior,delay))
        slot.prior = start
        while (slot.timings.isNotEmpty() && start-slot.timings.peekFirst().at > WINDOW)
            slot.timings.removeFirst()
    }
    private fun prune(s: State, now: Long) {
        val cutoff = now-WINDOW
        while (s.requests.isNotEmpty() && s.requests.peekFirst().at < cutoff) s.requests.removeFirst()
        while (s.evidence.size > 1 && s.evidence.elementAt(1).at <= cutoff) s.evidence.removeFirst()
        while (s.updates.isNotEmpty() && s.updates.peekFirst() < cutoff) s.updates.removeFirst()
        while (s.deltas.isNotEmpty() && s.deltas.peekFirst().at <= cutoff) s.deltas.removeFirst()
        val it = s.slots.iterator()
        while (it.hasNext()) {
            val slot = it.next().value
            while (slot.timings.isNotEmpty() && slot.timings.peekFirst().at < cutoff) slot.timings.removeFirst()
            if (now-slot.prior > WINDOW) it.remove()
        }
    }
    /** Calibrate on independent 30-second windows, not the last few responses.
     * Slow/variable sources use their observed mean timestamp interval; a fast
     * gauge near its polling cadence uses the median to avoid treating skipped
     * source ticks as slower source hardware. Never absorb degraded delivery
     * into the reference. A faster reference requires three consistent, healthy
     * non-overlapping windows with corroborating captured cadence. */
    private fun calibrate(s: State, now: Long, delay: Double?, freshMs: Double?) {
        if (now-s.first < WINDOW || s.lastCalibrationAt >= 0L && now-s.lastCalibrationAt < WINDOW) return
        if (s.lastCalibrationAt >= 0L && now-s.lastCalibrationAt > WINDOW+2000L) {
            s.candidateReference = null; s.consistentWindows = 0
        }
        if (s.deltas.size < MIN_DELTAS) {
            s.candidateReference = null; s.consistentWindows = 0
            return
        }
        s.lastCalibrationAt = now
        val sorted = s.deltas.map { it.interval }.sorted()
        val median = sorted[sorted.size/2].toDouble()
        val p90 = sorted[(sorted.size-1)*9/10].toDouble()
        val evidence = s.evidence.filter { it.at > now-WINDOW }
        val usable = evidence.count { it.usable && it.sourceAt != null && it.at-it.sourceAt <= it.maxAge }
        val healthy = s.badSince == null && evidence.isNotEmpty() &&
            usable.toDouble()/evidence.size >= 0.99 && p90 <= median*2.0 &&
            s.deltas.peekLast().at-s.deltas.peekFirst().at >= WINDOW*0.75
        if (!healthy) {
            s.candidateReference = null; s.consistentWindows = 0
            return
        }
        val measured = if (delay != null && median <= delay*1.25) median else sorted.average()
        if (s.reference == null) {
            s.reference = measured; s.ageBudget = p90
            return
        }
        val old = s.reference!!
        val captureTarget = maxOf(measured, delay ?: measured)
        if (measured >= old*0.90 || freshMs == null || freshMs > captureTarget*1.10) {
            s.candidateReference = null; s.consistentWindows = 0
            return
        }
        val prior = s.candidateReference
        if (prior == null || kotlin.math.abs(measured-prior) > prior*0.10) {
            s.candidateReference = measured; s.consistentWindows = 1
        } else {
            s.candidateReference = (prior*s.consistentWindows + measured)/(s.consistentWindows+1)
            s.consistentWindows++
        }
        if (s.consistentWindows >= 3) {
            s.reference = s.candidateReference
            s.ageBudget = p90
            s.candidateReference = null; s.consistentWindows = 0
        }
    }
    private fun cadence(s: State, owner: String): Double? {
        val a = s.requests.filter { it.owner == owner }.map { it.at }
        val d = a.zipWithNext { x,y -> y-x }.filter { it > 0L }.sorted()
        return if (d.size < 3) null else d[d.size/2].toDouble()
    }
    private fun quality(s: State, now: Long, periodic: Boolean): Triple<Double?,Double?,Double?> {
        val cutoff = maxOf(now-WINDOW,s.first)
        val es = s.evidence.toList().filter { it.at <= now }
        if (es.isEmpty()) return Triple(null,null,null)
        var f = 0.0; var c = 0.0; var b = 0.0
        for (i in es.indices) {
            val e = es[i]
            val from = maxOf(cutoff,e.at)
            // Conditional probes are evaluated only when actually requested;
            // their intentional idle time is not a network fault.
            val until = if (periodic) minOf(now,es.getOrNull(i+1)?.at ?: now) else minOf(now,e.at+1)
            if (until <= from) continue
            val duration = (until-from).toDouble()
            val source = e.sourceAt
            if (!e.usable || source == null) { b += duration; continue }
            if (!periodic) {
                if (e.at-source > e.maxAge) b += duration
                else if (e.newToken) f += duration else c += duration
                continue
            }
            val budget = s.ageBudget
            if (budget == null) {
                // No verified cadence yet: score expired time only. Do not
                // pretend that a slow initial sample establishes freshness.
                val expired = (until-maxOf(from,source+e.maxAge)).coerceAtLeast(0L)
                b += expired.toDouble()
                continue
            }
            val expiry = source+e.maxAge
            val freshUntil = minOf(expiry.toDouble(),source+budget)
            val freshTime = (minOf(until.toDouble(),freshUntil)-from).coerceIn(0.0,duration)
            val validTime = (minOf(until,expiry)-from).toDouble().coerceIn(0.0,duration)
            f += freshTime; c += validTime-freshTime; b += duration-validTime
        }
        if (periodic && s.ageBudget == null && es.any { it.usable }) return Triple(null,null,null)
        val total = f+c+b
        return if (total > 0.0) Triple(f*100/total,c*100/total,b*100/total)
            else Triple(null,null,null)
    }
    @Synchronized fun snapshot(now: Long, gaugePids: Set<String> = emptySet()): Snapshot {
        if (started < 0L) return Snapshot()
        if (evaluated >= 0L && now-evaluated < 1000L) return current
        evaluated = now
        val gauges = gaugePids.mapTo(HashSet<String>()) { key(it) }
        val rows = ArrayList<Pid>()
        for ((pid,s) in states) {
            prune(s,now)
            val owners = s.requests.map { it.owner }.toSet()
            val isGauge = pid in gauges && (owners.any { gauge(it) } || s.slots.isNotEmpty())
            val expected = running && (pid in required || isGauge)
            if (owners.isEmpty() && !expected) continue
            val periodic = expected || owners.any { !conditional(it) }
            val times = s.updates.toList()
            val freshMs = if (times.size >= 2) maxOf(
                (times.last()-times.first()).toDouble()/(times.size-1),
                (now-times.first()).toDouble()/times.size) else null
            val span = now-maxOf(s.first,now-WINDOW)
            val timings = s.slots.values.flatMap { it.timings.toList() }
            val actual = if (isGauge && timings.isNotEmpty()) timings.map { it.actual }.average()
                else owners.mapNotNull { cadence(s,it) }.minOrNull()
            val delay = if (isGauge && timings.isNotEmpty()) timings.map { it.delay }.average() else null
            if (running && periodic) calibrate(s,now,delay,freshMs)
            val ref = s.reference
            val q = if (!running) Triple(null,null,null) else if (expected && s.evidence.isEmpty() &&
                requiredSince >= 0L && now-requiredSince >= 5000L) Triple(0.0,0.0,100.0)
                else quality(s,now,periodic)
            // A deliberate manual polling interval is a capture limit, not a
            // delivery failure. Use the configured delay, not actual task timing:
            // real scheduler stalls must remain visible to the efficiency alarm.
            // The displayed reference and headroom still describe source cadence.
            val expectedInterval = ref?.let { maxOf(it, delay ?: it) }
            val eff = if (!running || !periodic || span < 5000L) null else when {
                q.third == 100.0 -> 0.0
                expectedInterval != null && freshMs != null -> (100*expectedInterval/freshMs).coerceIn(0.0,100.0)
                expectedInterval != null && span >= maxOf(5000.0,expectedInterval*3) -> 0.0
                else -> null
            }
            val expiry = s.evidence.peekLast()?.let { it.sourceAt?.plus(it.maxAge) }
            val badSince = s.badSince ?: expiry?.takeIf { it < now }
                ?: if (expected && s.evidence.isEmpty()) requiredSince.takeIf { it >= 0L } else null
            val sustained = if (running && periodic && badSince != null)
                (now-badSince).coerceAtLeast(0L) else 0L
            rows.add(Pid(pid,ref,freshMs,eff,q.first,q.second,q.third,actual,delay,
                s.requests.size,sustained,isGauge,periodic))
        }
        val eligible = rows.mapNotNull { it.efficiency }
        val quality = rows.filter { it.fresh != null && it.cached != null && it.bad != null }
        val eff = eligible.takeIf { it.isNotEmpty() }?.average()
        val fresh = quality.takeIf { it.isNotEmpty() }?.map { it.fresh!! }?.average()
        val cache = quality.takeIf { it.isNotEmpty() }?.map { it.cached!! }?.average()
        val bad = quality.takeIf { it.isNotEmpty() }?.map { it.bad!! }?.average()
        // Only the gauge-controlled PID can guide the manual polling setting.
        // If no such PID exists, report the fastest observed periodic source.
        val fastest = rows.filter { it.gauge && it.referenceMs != null }
            .minByOrNull { it.referenceMs!! }
            ?: rows.filter { it.periodic && it.referenceMs != null }.minByOrNull { it.referenceMs!! }
        // The polling dial measures execution against the configured delay,
        // independently of Torque delivery and background/APL/fuel PIDs.
        val execution = rows.mapNotNull { p ->
            val delay = p.delayMs; val actual = p.actualMs
            if (running && p.gauge && delay != null && actual != null && actual > 0)
                (100.0*delay/actual).coerceIn(0.0,100.0) else null
        }.takeIf { it.isNotEmpty() }?.average()
        // The dashboard delivery warning tracks PIDs actually used by gauges.
        // Optional auxiliary failures remain visible in the global diagnostic
        // statistics and per-PID rows, but must not permanently alarm the dial.
        val gaugeRows = rows.filter { it.gauge && it.periodic }
        val gaugeEfficiency = gaugeRows.mapNotNull { it.efficiency }
            .takeIf { it.isNotEmpty() }?.average()
        val deliveryRaw = stableMode(gaugeEfficiency, current.mode)
        val severe = gaugeRows.any { it.badForMs >= 5000L }
        val warning = gaugeRows.any { it.badForMs >= 2000L }
        val raw = when {
            !running -> PollingPerformanceMonitor.Mode.HIDDEN
            severe -> PollingPerformanceMonitor.Mode.RED
            deliveryRaw == PollingPerformanceMonitor.Mode.RED -> deliveryRaw
            warning -> PollingPerformanceMonitor.Mode.YELLOW
            else -> deliveryRaw
        }
        val reason = when {
            !running -> "inactive"
            severe || warning && deliveryRaw != PollingPerformanceMonitor.Mode.RED -> "sustained_pid_fault"
            eff == null -> "learning"
            raw == PollingPerformanceMonitor.Mode.HIDDEN -> "healthy"
            else -> "interval_delivery"
        }
        if (raw != candidate) { candidate = raw; candidateAt = now }
        val deliveryDuration = if (candidateAt >= 0L) now-candidateAt else 0L
        val confirmed = if (!running) PollingPerformanceMonitor.Mode.HIDDEN
            else if (candidateAt >= 0L && deliveryDuration >= 3000L) candidate else current.mode
        val pollingRaw = if (running) stableMode(execution, current.pollingMode) else PollingPerformanceMonitor.Mode.HIDDEN
        if (pollingRaw != pollingCandidate) { pollingCandidate = pollingRaw; pollingCandidateAt = now }
        val pollingDuration = if (pollingCandidateAt >= 0L) now-pollingCandidateAt else 0L
        val pollingConfirmed = if (!running) PollingPerformanceMonitor.Mode.HIDDEN
            else if (pollingCandidateAt >= 0L && pollingDuration >= 3000L) pollingCandidate else current.pollingMode
        val pollingReason = when {
            !running -> "inactive"
            execution == null -> "learning"
            pollingRaw == PollingPerformanceMonitor.Mode.HIDDEN -> "healthy"
            else -> "task_cadence"
        }
        val seconds = (now-started).coerceIn(0L,WINDOW)/1000.0
        val count = rows.count { it.attempts > 0 }
        current = Snapshot(count,if (seconds >= 1.0) rows.sumOf { it.attempts }/seconds else null,
            eff,fresh,cache,bad,fastest,eligible.size,quality.size,rows.count { it.periodic },rows,
            confirmed,if (confirmed != current.mode) now else current.changedAt,
            execution,pollingConfirmed,if (pollingConfirmed != current.pollingMode) now else current.pollingChangedAt,
            if (confirmed == raw) reason else current.deliveryReason,
            if (pollingConfirmed == pollingRaw) pollingReason else current.pollingReason,
            deliveryDuration,pollingDuration)
        return current
    }
    companion object {
        private const val WINDOW = 30_000L
        private const val MIN_DELTAS = 8
        /** Separate entry and recovery thresholds to prevent a healthy borderline
         * stream from repeatedly changing icon state. Sustained PID faults still
         * override this via the explicit severe/warning checks in snapshot(). */
        fun stableMode(value: Double?, previous: PollingPerformanceMonitor.Mode): PollingPerformanceMonitor.Mode {
            if (value == null) return PollingPerformanceMonitor.Mode.HIDDEN
            val raw = mode(value)
            return when (previous) {
                PollingPerformanceMonitor.Mode.HIDDEN ->
                    if (value >= 97.0) PollingPerformanceMonitor.Mode.HIDDEN else raw
                PollingPerformanceMonitor.Mode.BLUE -> when {
                    value >= 99.0 -> PollingPerformanceMonitor.Mode.HIDDEN
                    value < 94.0 -> raw
                    else -> PollingPerformanceMonitor.Mode.BLUE
                }
                PollingPerformanceMonitor.Mode.YELLOW -> when {
                    value >= 96.0 -> raw
                    value < 89.0 -> raw
                    else -> PollingPerformanceMonitor.Mode.YELLOW
                }
                PollingPerformanceMonitor.Mode.RED ->
                    if (value < 91.0) PollingPerformanceMonitor.Mode.RED else raw
            }
        }
        fun mode(value: Double?): PollingPerformanceMonitor.Mode = when {
            value == null || value >= 98.0 -> PollingPerformanceMonitor.Mode.HIDDEN
            value >= 95.0 -> PollingPerformanceMonitor.Mode.BLUE
            value >= 90.0 -> PollingPerformanceMonitor.Mode.YELLOW
            else -> PollingPerformanceMonitor.Mode.RED
        }
    }
}
