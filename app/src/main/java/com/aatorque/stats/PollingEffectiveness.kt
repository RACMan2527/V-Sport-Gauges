package com.aatorque.stats

/**
 * Advisory only. Compare existing manager-owned source/transport counter deltas
 * across manually selected rates. No extra reads, timers, persistence, automatic
 * setting changes, alerts or recovery actions. Capture is relative to the best
 * *observed* rate, never a claim about uncaptured ECU updates.
 */
internal class PollingEffectivenessMonitor {
    enum class Mode { LEARNING, OPTIMAL, TOO_FAST, TOO_SLOW }
    data class Scope(val session: Long, val ids: Set<String>, val gaugeIds: Set<String>, val native: Boolean = false)
    data class Counters(val intervals: Long, val sourceMs: Double, val attempts: Long, val responses: Long)
    /** Native worker counters, independent of manager sampling/read responses. */
    data class AcquisitionCounters(val generation: Long, val requests: Long, val failures: Long,
        val frames: Long, val deferred: Long, val expired: Long, val fuelGaps: Long)
    private data class Load(val failureRate: Double, val deferredPerFrame: Double,
        val expiredPerFrame: Double, val gaps: Long) {
        fun noWorseThan(slower: Load) =
            failureRate <= slower.failureRate + 0.02 &&
            deferredPerFrame <= slower.deferredPerFrame + maxOf(0.25, slower.deferredPerFrame*0.25) &&
            expiredPerFrame <= slower.expiredPerFrame + 0.05
        val safe get() = gaps == 0L && failureRate <= 0.05
        companion object {
            fun between(a: AcquisitionCounters?, b: AcquisitionCounters?): Load? {
                if (a == null || b == null || a.generation != b.generation) return null
                val requests = b.requests-a.requests
                val frames = b.frames-a.frames
                val failures = b.failures-a.failures
                val deferred = b.deferred-a.deferred
                val expired = b.expired-a.expired
                val gaps = b.fuelGaps-a.fuelGaps
                if (requests <= 0 || frames <= 0 || failures !in 0L..requests ||
                    deferred < 0 || expired < 0 || gaps < 0) return null
                return Load(failures.toDouble()/requests,deferred.toDouble()/frames,
                    expired.toDouble()/frames,gaps)
            }
        }
    }
    data class Snapshot(val mode: Mode = Mode.LEARNING, val capturePercent: Double? = null,
        val actualMs: Double? = null, val recommendedMs: Long? = null,
        val observedSourceMs: Double? = null, val referencePid: String? = null,
        val testedSettings: Int = 0, val timingReferencePid: String? = referencePid,
        val recommendationPrior: Boolean = false) {
        val timing: PollingTimingBalance? get() = PollingTimingBalance.from(actualMs, observedSourceMs)
    }
    private data class Rate(val freshPerSec: Double, val actualMs: Double, val sourceMs: Double)
    private data class Measurement(val at: Long, val rates: Map<String, Rate>, val load: Load?)
    private data class Window(val at: Long, val counters: Map<String, Counters>, val acquisition: AcquisitionCounters?)

    private var scope: Scope? = null
    private var adviceScope: Scope? = null
    private var advice: Long? = null
    private var adviceAt = 0L
    private var currentQualified = false
    private var setting: Long? = null
    private var settleUntil = 0L
    private var previousTick = Long.MIN_VALUE
    private var window: Window? = null
    private val measurements = LinkedHashMap<Long, Measurement>()
    @Volatile private var published = Snapshot()
    fun latest(): Snapshot = published

    // Called from the existing one-second background readiness check only.
    @Synchronized fun observe(now: Long, current: Scope?, periodMs: Long, eligible: Boolean,
                              acquisition: AcquisitionCounters? = null,
                              counters: () -> Map<String, Counters>) {
        if (current == null || scope != current) {
            scope = current
            measurements.clear()
            setting = null
            window = null
            currentQualified = false
        }
        if (current != null && adviceScope?.let { it.ids != current.ids || it.gaugeIds != current.gaugeIds || it.native != current.native } == true) {
            advice = null
            adviceScope = null
        }
        if (now - adviceAt > RETENTION_MS) advice = null
        if (current == null) {
            published = Snapshot(recommendedMs=advice,recommendationPrior=advice != null)
            return
        }
        measurements.entries.removeAll { now - it.value.at > RETENTION_MS }
        val paused = !eligible || (previousTick != Long.MIN_VALUE && now - previousTick > MAX_TICK_GAP_MS)
        previousTick = now
        if (setting != periodMs || paused) {
            setting = periodMs
            settleUntil = now + SETTLE_MS
            window = null
            currentQualified = false
        }
        if (!eligible) {
            // Retain measured advice while parked; never create a sample.
            published = prior(assess(periodMs),now,current)
            return
        }
        if (now >= settleUntil) {
            val start = window
            if (start == null) window = Window(now, counters(), acquisition)
            else if (now - start.at >= WINDOW_MS) {
                val end = counters()
                val elapsed = now - start.at
                // A stalled background scheduler must not produce a bogus rate.
                if (elapsed in WINDOW_MS..(WINDOW_MS + MAX_TICK_GAP_MS)) {
                    val rates = current.ids.mapNotNull { pid ->
                        val a = start.counters[pid] ?: return@mapNotNull null
                        val b = end[pid] ?: return@mapNotNull null
                        val fresh = b.intervals - a.intervals
                        val sourceMs = b.sourceMs - a.sourceMs
                        val attempts = b.attempts - a.attempts
                        val responses = b.responses - a.responses
                        if (fresh < MIN_FRESH || attempts < MIN_FRESH || responses < 0 ||
                            responses > attempts || responses.toDouble() / attempts < 0.95 ||
                            !sourceMs.isFinite() || sourceMs <= 0.0 || fresh > responses) return@mapNotNull null
                        pid to Rate(1000.0 * fresh / elapsed, elapsed.toDouble() / attempts, sourceMs / fresh)
                    }.toMap()
                    val load = Load.between(start.acquisition,acquisition)
                    currentQualified = rates.isNotEmpty() && (!current.native || load != null)
                    if (currentQualified) {
                        measurements.remove(periodMs)
                        measurements[periodMs] = Measurement(now, rates,load)
                        while (measurements.size > MAX_SETTINGS) measurements.remove(measurements.keys.first())
                    } else measurements.remove(periodMs)
                } else currentQualified = false
                window = Window(now, end, acquisition)
            }
        }
        published = prior(assess(periodMs),now,current)
    }

    private fun prior(snapshot: Snapshot, now: Long, current: Scope): Snapshot {
        if (snapshot.recommendedMs != null && currentQualified) {
            advice = snapshot.recommendedMs; adviceAt = now; adviceScope = current
            return snapshot
        }
        // A measured adverse result supersedes old advice. During settling or
        // recovery, keep a previous measured recommendation explicitly marked prior.
        if (currentQualified && snapshot.recommendedMs == null && setting == advice &&
            snapshot.testedSettings >= 2) advice = null
        return snapshot.copy(recommendedMs=advice,recommendationPrior=advice != null)
    }

    private fun assess(period: Long): Snapshot {
        val measured = measurements[period]?.takeIf { currentQualified }
        // The reference is the fastest observed valid, advancing PID; compare
        // that exact ID at every rate, not a mixture of slower/derived signals.
        val reference = measurements.values.flatMap { it.rates.entries }
            .maxWithOrNull(compareBy<Map.Entry<String, Rate>> { it.value.freshPerSec }.thenBy { it.key })
            ?: return Snapshot(testedSettings = measurements.size)
        val ref = reference.key
        val best = reference.value.freshPerSec
        val rates = measurements.mapNotNull { (setting, sample) ->
            sample.rates[ref]?.let { setting to it }
        }.toMap()
        val actual = measured?.rates?.get(ref)
        if (actual == null) {
            // A current qualified PID still provides timing, even if the historical
            // comparison reference was not observed in this setting's window.
            val timing = measured?.rates?.entries
                ?.maxWithOrNull(compareBy<Map.Entry<String, Rate>> { it.value.freshPerSec }.thenBy { it.key })
            return Snapshot(actualMs = timing?.value?.actualMs, observedSourceMs = timing?.value?.sourceMs,
                referencePid = ref, testedSettings = rates.size, timingReferencePid = timing?.key)
        }
        val percent = (100.0 * actual.freshPerSec / best).coerceIn(0.0, 100.0)
        fun safe(setting: Long, rate: Rate): Boolean {
            if (rate.actualMs > setting * 1.20) return false
            if (scope?.native != true) return true
            val load = measurements[setting]?.load ?: return false
            if (!load.safe) return false
            // Evaluate normalized acquisition pressure against every safe, slower
            // comparable setting. Ordinary scheduler deferrals are not failures.
            return rates.keys.filter { it > setting }.all { slower ->
                val baseline = measurements[slower]?.load
                baseline == null || !baseline.safe || load.noWorseThan(baseline)
            }
        }
        val qualified = rates.filter { (setting,rate) ->
            rate.freshPerSec >= best * MIN_CAPTURE && safe(setting,rate)
        }.keys
        // Two comparable measured settings are required. Choose the fastest
        // sustainable capture, never the slowest point on a capture plateau.
        val recommended = if (rates.size >= 2) qualified.minOrNull() else null
        val mode = when {
            rates.size < 2 -> Mode.LEARNING
            recommended != null && period < recommended -> Mode.TOO_FAST
            percent < MIN_CAPTURE * 100 && period > (recommended ?: rates.keys.minOrNull() ?: period) -> Mode.TOO_SLOW
            recommended == null -> Mode.LEARNING
            period in qualified -> Mode.OPTIMAL
            else -> Mode.LEARNING
        }
        return Snapshot(mode, if (rates.size >= 2) percent else null, actual.actualMs,
            recommended, actual.sourceMs, ref, rates.size)
    }

    companion object {
        private const val WINDOW_MS = 20_000L
        private const val SETTLE_MS = 3_000L
        private const val MAX_TICK_GAP_MS = 3_000L
        private const val RETENTION_MS = 10 * 60_000L
        private const val MIN_FRESH = 15L
        private const val MAX_SETTINGS = 16
        private const val MIN_CAPTURE = 0.95
    }
}

/** Timing balance, not an estimate of capture or ECU utilization. */
internal data class PollingTimingBalance(val headroomMs: Double, val overlapPercent: Double) {
    companion object {
        fun from(actualMs: Double?, sourceMs: Double?): PollingTimingBalance? {
            if (actualMs == null || sourceMs == null || !actualMs.isFinite() || !sourceMs.isFinite() ||
                actualMs <= 0.0 || sourceMs <= 0.0) return null
            return PollingTimingBalance(sourceMs - actualMs,
                100.0 * (minOf(actualMs, sourceMs) / maxOf(actualMs, sourceMs)))
        }
    }
}

/** Count share is presentation only. No active PIDs means unavailable. */
internal fun pidHealthPercent(connected: Boolean, count: Int, active: Int): Double? =
    if (!connected || active <= 0) null else 100.0 * count.coerceIn(0, active) / active
