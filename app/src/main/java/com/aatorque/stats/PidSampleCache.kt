package com.aatorque.stats

/** Passive, bounded process-wide cache. No Torque calls or disk I/O.
 * A lifecycle owner opens/closes a generation; acquisition and recording can share it.
 * Existing pollers capture that generation before reading and publish afterwards. */
object PidSampleCache {
    data class Sample(
        val pid: String, val value: Double?, val sourceToken: Long,
        val observedAtMs: Long, val firstSeenAtMs: Long,
        val quality: PidValidator.Quality, val generation: Long,
        val sourceAgeAtObservationMs: Long?, val changedTokenObserved: Boolean,
        val sourceIntervalMs: Long? = null, val freshnessLimitMs: Long = AplPidInventory.maxAgeMs(pid),
        val suspectReason: String? = null
    ) {
        fun ageMs(nowMs: Long): Long? {
            val elapsed = (nowMs - observedAtMs).coerceAtLeast(0L)
            return sourceAgeAtObservationMs?.plus(elapsed)
                ?: if (changedTokenObserved) (nowMs - firstSeenAtMs).coerceAtLeast(0L) else null
        }
    }

    private val trackedIds = CorePidInventory.ids + AplPidInventory.ids
    private val lock = Any()
    private val latest = HashMap<String, Sample>()
    private val lastUsable = HashMap<String, Sample>()
    private val regularAt = HashMap<String, Long>()
    private val intervals = HashMap<String, ArrayDeque<Long>>()
    private data class Counts(var gauge: Long = 0, var supplemental: Long = 0,
        var fuel: Long = 0, var minimum: Long = 0, var changes: Long = 0,
        var repeated: Long = 0, var suspect: Long = 0, var duration: Long = 0, var completed: Long = 0)
    private val counts = HashMap<String, Counts>()

    fun request(generation: Long?, pid: String, producer: String, now: Long) = synchronized(lock) {
        if (generation == null || active != generation || pid !in trackedIds) return@synchronized
        val c = counts.getOrPut(pid) { Counts() }
        when (producer) {
            "gauge" -> { c.gauge++; regularAt[pid] = now }
            "apl" -> c.supplemental++
            "fuel" -> c.fuel++
            "minimum" -> c.minimum++
        }
    }
    fun completed(generation: Long?, pid: String, durationMs: Long) = synchronized(lock) {
        if (generation == null || active != generation || pid !in trackedIds) return@synchronized
        val c = counts.getOrPut(pid) { Counts() }
        c.duration += durationMs.coerceAtLeast(0L)
        c.completed++
    }
    /** A gauge may have reused a physical supplemental result. Record ownership
     * without inventing a request or response in the transport metrics. */
    fun regularOwnerObserved(generation: Long?, pid: String, now: Long) = synchronized(lock) {
        if (generation != null && active == generation && pid in trackedIds) regularAt[pid] = now
    }

    fun regularPolling(generation: Long, pid: String, now: Long, period: Long): Boolean = synchronized(lock) {
        if (active != generation) return@synchronized false
        regularAt[pid]?.let { now - it <= maxOf(350L, period * 3) } ?: false
    }

    /** Distinct source timestamps, never cached repeat frequency. */
    private fun learnInterval(pid: String, previous: Sample?, token: Long): Long? {
        if (previous != null && token > previous.sourceToken && previous.sourceToken >= 1_000_000_000_000L &&
            token >= 1_000_000_000_000L) {
            val delta = token - previous.sourceToken
            if (delta in 1L..5000L) {
                val history = intervals.getOrPut(pid) { ArrayDeque() }
                if (history.size >= 12) history.removeFirst()
                history.addLast(delta)
            }
        }
        val history = intervals[pid] ?: return null
        if (history.size < 3) return null
        val sorted = history.sorted()
        return sorted[sorted.lastIndex * 3 / 4]
    }
    fun triggerAgeLimit(pid: String, interval: Long?): Long {
        if (pid !in AplPidInventory.triggerIds) return AplPidInventory.maxAgeMs(pid)
        return if (interval == null) 400L else (interval + 400L).coerceIn(400L, 2000L)
    }
    fun drainMetrics(generation: Long, now: Long, elapsed: Long): List<String> = synchronized(lock) {
        if (active != generation) return@synchronized emptyList()
        val result = AplPidInventory.requirements.map { item ->
            val c = counts[item.id] ?: Counts()
            val sample = latest[item.id]
            val seconds = elapsed.coerceAtLeast(1L) / 1000.0
            val mean = if (c.completed > 0) c.duration.toDouble() / c.completed else null
            "pid=${item.key} gauge=${c.gauge} apl=${c.supplemental} fuel=${c.fuel} minimum=${c.minimum}" +
                " distinct=${c.changes} repeated=${c.repeated} suspect=${c.suspect}" +
                " observedHz=${c.changes / seconds} intervalMs=${sample?.sourceIntervalMs}" +
                " ageMs=${sample?.ageMs(now)} limitMs=${sample?.freshnessLimitMs} meanRequestMs=$mean"
        }
        counts.clear()
        result
    }
    private val manager = PidDataManager.process
    private var dataSession: PidDataStore.Session? = null
    private var coreSubscription: PidDataManager.Subscription? = null
    @Volatile private var active: Long? = null

    fun generation(): Long? = active
    fun beginSession(nowMs: Long = 0L, wallMs: Long = 0L): Long = synchronized(lock) {
        latest.clear()
        lastUsable.clear(); regularAt.clear(); intervals.clear(); counts.clear()
        coreSubscription?.close()
        coreSubscription = manager.subscribe("core-readiness", CorePidInventory.ids)
        manager.data.beginSession(nowMs, wallMs).also { dataSession = it }.generation.also { active = it }
    }
    fun endSession(generation: Long) = synchronized(lock) {
        if (active == generation) {
            active = null
            dataSession?.let(manager.data::endSession)
            dataSession = null
            coreSubscription?.close()
            coreSubscription = null
            latest.clear()
            lastUsable.clear(); regularAt.clear(); intervals.clear(); counts.clear()
        }
    }

    // A physical source timestamp identifies one observation. A different
    // value for that same token is not a new observation. Do not apply this
    // rule to derived horsepower/torque or unrelated optional calculations.
    private val strictIdentity = CorePidInventory.ids + "11,0"
    private fun conflicts(previous: Sample?, pid: String, value: Double?, token: Long): Boolean =
        pid in strictIdentity && previous != null && token == previous.sourceToken &&
            value != null && previous.value != value

    fun conflictingValue(generation: Long, pid: String, value: Double, token: Long): Boolean =
        synchronized(lock) {
            active == generation && conflicts(lastUsable[pid], pid, value, token)
        }

    fun publish(generation: Long?, pid: String, value: Double?, token: Long,
                quality: PidValidator.Quality,
                observedAtMs: Long = android.os.SystemClock.elapsedRealtime(),
                wallMs: Long = System.currentTimeMillis(),
                suspectReason: String? = null,
                requestedAtMs: Long = observedAtMs): Sample? {
        if (generation == null || pid !in trackedIds) return null
        return synchronized(lock) {
            if (active != generation) return@synchronized null
            val previous = lastUsable[pid]
            if ((latest[pid]?.observedAtMs ?: Long.MIN_VALUE) > observedAtMs) return@synchronized null
            val usable = quality != PidValidator.Quality.SUSPECT &&
                AplReadPolicy.plausible(pid, value, token) &&
                (pid != CorePidInventory.OBD_SPEED || value != null && value in 0.0..255.0) &&
                !conflicts(previous, pid, value, token) &&
                (token < 1_000_000_000_000L || token <= wallMs)
            if (usable && previous != null && token < previous.sourceToken &&
                token >= 1_000_000_000_000L && previous.sourceToken >= 1_000_000_000_000L) return@synchronized null
            // The manager accepts every core/APL observation before the recorder's
            // consumer-specific age and distinct-token projection is updated.
            run {
                val session = dataSession ?: return@synchronized null
                val outcome = if (usable) PidDataStore.Outcome.VALID else
                    if (suspectReason == "missing_timestamp" || suspectReason == "response_size") PidDataStore.Outcome.MISSING
                    else if (suspectReason?.startsWith("exception_") == true) PidDataStore.Outcome.UNRESPONSIVE
                    else PidDataStore.Outcome.INVALID
                if (!manager.data.publish(session, pid, requestedAtMs, observedAtMs, wallMs, outcome,
                        if (usable) value else null, token, suspectReason, requireStableValueForToken = pid in strictIdentity)) return@synchronized null
            }
            val same = previous?.sourceToken == token
            val firstSeen = if (same) previous!!.firstSeenAtMs else observedAtMs
            val changed = if (same) previous!!.changedTokenObserved else previous != null && usable
            val epochAge = if (token >= 1_000_000_000_000L && token <= wallMs) wallMs - token else null
            val age = if (same) previous!!.ageMs(observedAtMs)?.let { old -> maxOf(old, epochAge ?: old) } ?: epochAge else epochAge
            val classified = when {
                !usable -> PidValidator.Quality.SUSPECT
                same -> PidValidator.Quality.STALE
                else -> PidValidator.Quality.VALID
            }
            val c = counts.getOrPut(pid) { Counts() }
            if (!usable) c.suspect++ else if (same) c.repeated++ else c.changes++
            val interval = if (usable && !same) learnInterval(pid, previous, token) else previous?.sourceIntervalMs
            // Untrusted raw values are recorded at acquisition in diagnostic
            // logs, never published as an associated APL telemetry value.
            val sample = Sample(pid, if (usable) value else null, token, observedAtMs, firstSeen,
                classified, generation, age, changed, interval, triggerAgeLimit(pid, interval),
                if (usable) null else suspectReason)
            latest[pid] = sample
            if (usable) lastUsable[pid] = sample
            sample
        }
    }

    data class CoreSnapshot(val latest: Map<String, Sample>, val lastUsable: Map<String, Sample>)

    /** Read current and last usable core observations atomically within one generation. */
    fun coreSnapshot(generation: Long): CoreSnapshot = synchronized(lock) {
        if (active != generation) CoreSnapshot(emptyMap(), emptyMap())
        else CoreSnapshot(latest.filterKeys { it in CorePidInventory.ids },
            lastUsable.filterKeys { it in CorePidInventory.ids })
    }

    fun snapshot(generation: Long): Map<String, Sample> = synchronized(lock) {
        if (active == generation) HashMap(latest) else emptyMap()
    }
}
