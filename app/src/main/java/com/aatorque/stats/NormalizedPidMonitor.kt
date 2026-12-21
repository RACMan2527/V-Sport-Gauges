package com.aatorque.stats

/** Passive, session-wide diagnostics for every Torque value request. Unique PID
 * identity includes the complete Torque ID, not a gauge name or consumer.
 * No IPC, disk I/O or scheduling is performed here. */
internal class NormalizedPidMonitor {
    data class Pid(val id: String, val referenceMs: Double?, val freshMs: Double?,
        val efficiency: Double?, val fresh: Double?, val cached: Double?, val bad: Double?,
        val actualMs: Double?, val delayMs: Double?, val attempts: Int,
        val badForMs: Long, val gauge: Boolean, val periodic: Boolean,
        val expiredForMs: Long = 0L, val responding: Boolean? = null, val responseAgeMs: Long? = null,
        val validCacheHeld: Boolean = false, val alertTracked: Boolean = false,
        val faultForMs: Long = 0L)
    data class Snapshot(val active: Int = 0, val readsPerSec: Double? = null,
        val efficiency: Double? = null, val fresh: Double? = null, val cached: Double? = null,
        val bad: Double? = null, val fastest: Pid? = null, val intervalScored: Int = 0,
        val qualityScored: Int = 0, val periodic: Int = 0, val rows: List<Pid> = emptyList(),
        val mode: PollingPerformanceMonitor.Mode = PollingPerformanceMonitor.Mode.HIDDEN,
        val changedAt: Long = 0L, val pollingEfficiency: Double? = null,
        val pollingMode: PollingPerformanceMonitor.Mode = PollingPerformanceMonitor.Mode.HIDDEN,
        val pollingChangedAt: Long = 0L, val deliveryReason: String = "inactive",
        val pollingReason: String = "inactive", val deliveryDurationMs: Long = 0L,
        val pollingDurationMs: Long = 0L, val heldCaches: Int = 0,
        val deliveryAlertEfficiency: Double? = null)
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
        var invalidSince: Long? = null
        var expiredSince: Long? = null
        var lastResponseAt: Long? = null
        var responding: Boolean? = null
        var cacheHeld = false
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
            s.invalidSince = null; s.expiredSince = null
            s.lastResponseAt = null; s.responding = null; s.cacheHeld = false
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
                s.lastUpdate = -1L; s.lastFreshToken = 0L; s.invalidSince = null; s.expiredSince = null
                s.lastResponseAt = null; s.responding = null; s.cacheHeld = false
                s.lastCalibrationAt = -1L; s.candidateReference = null; s.consistentWindows = 0
            }
            s.lastRequest = now
            s.requests.addLast(Request(now, owner))
            while (s.requests.isNotEmpty() && now-s.requests.peekFirst().at > WINDOW)
                s.requests.removeFirst()
        }
    }
    /** Availability is observed from the API result, independently of value and timestamp validation. */
    @Synchronized fun response(session: Long, ids: Array<String>, received: Boolean, now: Long) {
        if (session != generation || started < 0L) return
        for (pid in ids) {
            val s = states[key(pid)] ?: continue
            s.responding = received
            if (received) s.lastResponseAt = now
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
                    if (delta in 1L..WINDOW && s.invalidSince == null && s.expiredSince == null && running)
                        s.deltas.addLast(Delta(now,delta))
                    s.lastUpdate = now
                    s.lastFreshToken = token
                }
                s.token = token; s.sourceAt = now-age
            }
            if (absolute) s.sourceAt = now-(wall-token)
            s.invalidSince = null
            if (now-s.sourceAt <= maxAge) s.expiredSince = null
            else if (s.expiredSince == null) s.expiredSince = now
        } else {
            if (s.invalidSince == null) s.invalidSince = now
            s.expiredSince = null
        }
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
        val healthy = s.invalidSince == null && s.expiredSince == null && evidence.isNotEmpty() &&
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
                if (e.newToken && e.at-source <= e.maxAge) f += duration else c += duration
                continue
            }
            val budget = s.ageBudget
            if (budget == null) {
                // No verified cadence yet: leave periodic quality unscored.
                continue
            }
            val expiry = source+e.maxAge
            val freshUntil = minOf(expiry.toDouble(),source+budget)
            val freshTime = (minOf(until.toDouble(),freshUntil)-from).coerceIn(0.0,duration)
            // Age reduces freshness, not numeric validity. Invalid responses
            // are counted separately above; do not turn a cache hit into bad data.
            f += freshTime; c += duration-freshTime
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
            // delivery failure. Include only the same bounded fixed-delay
            // allowance used by the polling score, never actual slow task timing.
            // The displayed reference and headroom still describe source cadence.
            val expectedInterval = ref?.let { maxOf(it, delay?.let { configured -> PollingPerformanceMonitor.targetMs(configured) } ?: it) }
            val eff = if (!running || !periodic || span < 5000L) null else when {
                q.third == 100.0 -> 0.0
                expectedInterval != null && freshMs != null -> (100*expectedInterval/freshMs).coerceIn(0.0,100.0)
                expectedInterval != null && (times.isEmpty() || !s.cacheHeld) && span >= maxOf(5000.0,expectedInterval*3) -> 0.0
                else -> null
            }
            val expiry = s.evidence.peekLast()?.let { it.sourceAt?.plus(it.maxAge) }
            val badSince = s.invalidSince
                ?: if (expected && s.evidence.isEmpty()) requiredSince.takeIf { it >= 0L } else null
            val expiredSince = s.expiredSince ?: expiry?.takeIf { it < now }
            val sustained = if (running && periodic && badSince != null)
                (now-badSince).coerceAtLeast(0L) else 0L
            val expired = if (running && periodic && expiredSince != null)
                (now-expiredSince).coerceAtLeast(0L) else 0L
            val latest = s.evidence.peekLast()
            val core = pid in CorePidInventory.ids
            val responseAge = s.lastResponseAt?.let { (now-it).coerceAtLeast(0L) }
            // A valid value repeatedly returned by Torque is not evidence of a
            // failed transport. Non-core sources may legitimately stop advancing.
            // Exclude a held cache from cadence scoring, not from quality reporting.
            val responseLimit = if (pid.startsWith("ff") || pid == "2f,0") 15_000L else 5_000L
            val sourceHoldThreshold = latest?.let {
                minOf(it.maxAge.toDouble(), maxOf(1000.0, 3*(expectedInterval ?: it.maxAge.toDouble())))
            }
            val held = running && periodic && !core && latest?.usable == true &&
                !latest.newToken && sustained == 0L && s.responding == true &&
                responseAge != null && responseAge <= responseLimit &&
                latest.sourceAt != null && sourceHoldThreshold != null &&
                now-latest.sourceAt >= sourceHoldThreshold
            if (held && !s.cacheHeld) {
                // Do not drag the legitimate stationary/unchanged period into
                // the next active cadence window. Preserve quality history.
                s.updates.clear(); s.deltas.clear()
                s.lastUpdate = -1L; s.lastFreshToken = 0L
            }
            s.cacheHeld = held
            val tracked = running && periodic && (pid in gauges || (core && expected))
            val missingResponse = if (responseAge != null)
                (responseAge-responseLimit).coerceAtLeast(0L) else 0L
            val fault = if (tracked) maxOf(sustained, missingResponse,
                if (core) expired else 0L) else 0L
            rows.add(Pid(pid,ref,freshMs,eff,q.first,q.second,q.third,actual,delay,
                s.requests.size,sustained,isGauge,periodic,expired,s.responding,
                responseAge,held,tracked,fault))
        }
        val eligible = rows.filterNot { it.validCacheHeld }.mapNotNull { it.efficiency }
        val quality = rows.filter { it.fresh != null && it.cached != null && it.bad != null }
        val eff = eligible.takeIf { it.isNotEmpty() }?.average()
        val fresh = quality.takeIf { it.isNotEmpty() }?.map { it.fresh!! }?.average()
        val cache = quality.takeIf { it.isNotEmpty() }?.map { it.cached!! }?.average()
        val bad = quality.takeIf { it.isNotEmpty() }?.map { it.bad!! }?.average()
        // Only the gauge-controlled PID can guide the manual polling setting.
        // If no such PID exists, report the fastest observed periodic source.
        val fastest = rows.filter { it.gauge && !it.validCacheHeld && it.referenceMs != null }
            .minByOrNull { it.referenceMs!! }
            ?: rows.filter { it.periodic && !it.validCacheHeld && it.referenceMs != null }.minByOrNull { it.referenceMs!! }
        // The polling dial measures execution against the configured delay
        // plus bounded fixed-delay overhead, independently of source freshness.
        val execution = rows.mapNotNull { p ->
            val delay = p.delayMs; val actual = p.actualMs
            if (running && p.gauge && delay != null && actual != null && actual > 0)
                PollingPerformanceMonitor.efficiency(delay,actual) else null
        }.takeIf { it.isNotEmpty() }?.average()
        // Dashboard warnings cover displayed gauges and required core sources.
        // Optional auxiliary faults remain visible in the global statistics.
        val alertRows = rows.filter { it.alertTracked && !it.validCacheHeld }
        val alertEfficiency = alertRows.mapNotNull { it.efficiency }
            .takeIf { it.isNotEmpty() }?.average()
        val deliveryRaw = stableDeliveryMode(alertEfficiency, current.mode)
        val severe = alertRows.any { it.faultForMs >= 5000L }
        val warning = alertRows.any { it.faultForMs >= 2000L }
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
            deliveryDuration,pollingDuration,rows.count { it.validCacheHeld },alertEfficiency)
        return current
    }
    companion object {
        private const val WINDOW = 30_000L
        private const val MIN_DELTAS = 8
        // Polling and the detailed global diagnostic scale retain their existing
        // thresholds. Only the dashboard delivery alert uses the separate bands.
        fun stableMode(value: Double?, previous: PollingPerformanceMonitor.Mode) =
            PollingPerformanceMonitor.stableMode(value,previous)

        fun mode(value: Double?) = PollingPerformanceMonitor.mode(value)

        /** Delivery warnings are independent of polling and global diagnostics.
         * Worsening crosses the nominal threshold; recovery requires 0.5
         * additional percentage points. The existing 3-second confirmation
         * and sustained-fault overrides are applied by snapshot(). */
        fun deliveryMode(value: Double?): PollingPerformanceMonitor.Mode = when {
            value == null || value >= 95.0 -> PollingPerformanceMonitor.Mode.HIDDEN
            value >= 90.0 -> PollingPerformanceMonitor.Mode.BLUE
            value >= 80.0 -> PollingPerformanceMonitor.Mode.YELLOW
            else -> PollingPerformanceMonitor.Mode.RED
        }

        fun stableDeliveryMode(value: Double?, previous: PollingPerformanceMonitor.Mode): PollingPerformanceMonitor.Mode {
            if (value == null) return PollingPerformanceMonitor.Mode.HIDDEN
            val raw = deliveryMode(value)
            return if (raw.ordinal < previous.ordinal) deliveryMode(value - 0.5) else raw
        }
    }
}
