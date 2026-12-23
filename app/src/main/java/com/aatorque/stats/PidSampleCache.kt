package com.aatorque.stats

/** Compatibility interface for the manager's immutable core/APL projections.
 * All raw readings and projection state live in PidDataStore, not a second cache. */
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

    private val manager get() = PidDataManager.process
    private val lock = Any()
    private var coreSubscription: PidDataManager.Subscription? = null

    fun generation(): Long? = manager.data.activeSession()?.generation
    private fun session(generation: Long?): PidDataStore.Session? =
        manager.data.activeSession()?.takeIf { it.generation == generation }

    fun beginSession(nowMs: Long = 0L, wallMs: Long = 0L): Long = synchronized(lock) {
        coreSubscription?.close()
        coreSubscription = manager.subscribe("core-readiness", CorePidInventory.ids)
        manager.data.beginSession(nowMs, wallMs).generation
    }
    fun endSession(generation: Long) = synchronized(lock) {
        session(generation)?.let {
            manager.data.endSession(it)
            coreSubscription?.close()
            coreSubscription = null
        }
    }

    fun request(generation: Long?, pid: String, producer: String, now: Long) {
        if (producer == "gauge") regularOwnerObserved(generation, pid, now)
    }
    fun regularOwnerObserved(generation: Long?, pid: String, now: Long) {
        session(generation)?.let { manager.data.regularOwner(it, pid, now) }
    }
    fun regularPolling(generation: Long, pid: String, now: Long, period: Long): Boolean =
        session(generation)?.let { manager.data.regularPolling(it, pid, now, period) } ?: false

    fun triggerAgeLimit(pid: String, interval: Long?): Long {
        if (pid !in AplPidInventory.triggerIds) return AplPidInventory.maxAgeMs(pid)
        return if (interval == null) 400L else (interval + 400L).coerceIn(400L, 2000L)
    }

    fun conflictingValue(generation: Long, pid: String, value: Double, token: Long): Boolean =
        session(generation)?.let { manager.data.conflictingValue(it, pid, value, token) } ?: false

    fun publish(generation: Long?, pid: String, value: Double?, token: Long,
                quality: PidValidator.Quality,
                observedAtMs: Long = android.os.SystemClock.elapsedRealtime(),
                wallMs: Long = System.currentTimeMillis(),
                suspectReason: String? = null,
                requestedAtMs: Long = observedAtMs): Sample? =
        session(generation)?.let { manager.data.publishTracked(it, pid, value, token, quality,
            observedAtMs, wallMs, suspectReason, requestedAtMs) }

    data class CoreSnapshot(val latest: Map<String, Sample>, val lastUsable: Map<String, Sample>)
    fun coreSnapshot(generation: Long): CoreSnapshot =
        session(generation)?.let(manager.data::coreProjection) ?: CoreSnapshot(emptyMap(), emptyMap())

    fun snapshot(generation: Long): Map<String, Sample> =
        session(generation)?.let { manager.data.projectionSnapshot(it, AplPidInventory.ids) } ?: emptyMap()
}
