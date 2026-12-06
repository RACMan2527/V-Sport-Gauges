package com.aatorque.stats

import android.location.Location
import android.os.SystemClock
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Shared GPS consumer. Network and matching never run on the gauge/UI thread. */
object SpeedLimitController {
    private val provider = OverpassRoadProvider()
    private val network = Executors.newSingleThreadExecutor()
    private val matcher = Executors.newSingleThreadExecutor()
    private val areas = ArrayList<OverpassRoadProvider.Area>()
    private var generation = 0L
    private var active = false
    private var projected = false
    private var attachedViews = 0
    private var fetching = false
    private var matching = false
    private var retryAt = 0L
    private var failures = 0
    private var candidate: SpeedLimitRoads.Match? = null
    private var confirmed: SpeedLimitRoads.Match? = null
    private var lastFixMs = -1L
    private var lastConfirmedMs = -1L
    private var unknownCandidateId: Long? = null
    private var queryCount = 0L
    private var coveredFixes = 0L
    private var uncoveredFixes = 0L
    private var matchedFixes = 0L
    private var evictions = 0L
    private var distanceMetres = 0.0
    private var previousPoint: SpeedLimitRoads.Point? = null
    private var previousPointMs = -1L
    private var sessionStarted = 0L
    private var lastReason: String? = null
    private var lastLimit: Int? = null

    private fun reportState(reason: String, limit: Int? = null) {
        if (lastReason == reason && lastLimit == limit) return
        lastReason = reason
        lastLimit = limit
        DiagnosticLog.event("SPEED_LIMIT_STATE", "reason=$reason postedMph=${limit ?: "-"}")
    }

    data class Reading(val postedMph: Int, val deltaMph: Double?, val fixMs: Long, val retained: Boolean = false)
    @Volatile private var reading: Reading? = null

    @JvmStatic fun current(): Reading? = reading?.takeIf {
        SystemClock.elapsedRealtime() - it.fixMs in 0L..5000L
    }

    @JvmStatic @Synchronized fun viewAttached() {
        attachedViews++
        startSession()
    }

    @JvmStatic @Synchronized fun viewDetached() {
        attachedViews = (attachedViews - 1).coerceAtLeast(0)
        if (attachedViews == 0 && !projected) endSession()
    }

    @JvmStatic @Synchronized fun projectionStarted() {
        projected = true
        startSession()
    }

    @JvmStatic @Synchronized fun projectionEnded() {
        projected = false
        endSession()
        if (attachedViews > 0) startSession()
    }

    @JvmStatic @Synchronized fun startSession() {
        if (active) return
        active = true
        generation++
        sessionStarted = SystemClock.elapsedRealtime()
        DiagnosticLog.event("SPEED_LIMIT_SESSION_START", "session=$generation")
    }

    @JvmStatic @Synchronized fun endSession() {
        if (active) DiagnosticLog.event("SPEED_LIMIT_SESSION_SUMMARY",
            "session=$generation elapsedMs=${SystemClock.elapsedRealtime()-sessionStarted} queries=$queryCount cacheHitFixes=$coveredFixes cacheMissFixes=$uncoveredFixes validMatches=$matchedFixes evictions=$evictions observedMiles=${distanceMetres/1609.344} areas=${areas.size}")
        active = false
        generation++
        queryCount = 0
        coveredFixes = 0
        uncoveredFixes = 0
        matchedFixes = 0
        evictions = 0
        distanceMetres = 0.0
        previousPoint = null
        previousPointMs = -1L
        lastReason = null
        lastLimit = null
        // Keep the bounded in-memory road cache across sessions.
        fetching = false
        matching = false
        // Preserve network cooldown across dashboard close/reopen.
        candidate = null
        confirmed = null
        lastFixMs = -1
        lastConfirmedMs = -1L
        unknownCandidateId = null
        reading = null
    }

    private fun retainOrClear(now: Long) {
        val previous = reading
        if (previous != null && now - lastConfirmedMs in 0L..5000L) {
            reading = previous.copy(retained = true)
        } else {
            confirmed = null
            reading = null
        }
    }

    @JvmStatic @Synchronized fun observe(location: Location) {
        if (!active || (!projected && attachedViews == 0)) return
        val fix = location.elapsedRealtimeNanos / 1_000_000L
        val now = SystemClock.elapsedRealtime()
        if (fix <= lastFixMs || now - fix !in 0L..3500L) return
        if (lastFixMs >= 0 && fix - lastFixMs > 3500L) {
            candidate = null
            retainOrClear(now)
        }
        lastFixMs = fix
        if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy > 20f) {
            candidate = null
            retainOrClear(now)
            previousPoint = null
            previousPointMs = -1L
            reportState("gps_accuracy")
            return
        }
        val p = SpeedLimitRoads.Point(location.latitude, location.longitude)
        previousPoint?.let {
            val dt = fix - previousPointMs
            val distance = SpeedLimitRoads.distance(it,p)
            if (dt in 1L..3500L && distance <= 70.0 * dt / 1000.0 &&
                location.hasSpeed() && location.speed >= 2f) distanceMetres += distance
        }
        previousPoint = p
        previousPointMs = fix
        val epoch = generation
        if (!fetching && now >= retryAt && areas.none { it.contains(p, 0.20) }) {
            fetching = true
            retryAt = now + 60_000L
            queryCount++
            val id = "$epoch-$queryCount"
            val reason = if (failures > 0) "retry" else if (areas.isEmpty()) "initial" else "coverage_boundary"
            DiagnosticLog.event("SPEED_LIMIT_QUERY", "id=$id reason=$reason areas=${areas.size} observedMiles=${distanceMetres/1609.344}")
            network.execute {
                val result = runCatching { provider.fetch(p,id) {
                    synchronized(this) { active && generation == epoch && (projected || attachedViews > 0) }
                } }
                synchronized(this) {
                    if (active && generation == epoch) {
                        fetching = false
                        result.onSuccess {
                            areas.add(it)
                            // Bound memory on unusually long trips; recent areas stay reusable.
                            if (areas.size > 24) {
                                val removed = areas.removeAt(0)
                                evictions++
                                DiagnosticLog.event("SPEED_LIMIT_CACHE_EVICT", "id=$id roads=${removed.roads.size} areas=${areas.size}")
                            }
                            failures = 0
                            retryAt = maxOf(retryAt, SystemClock.elapsedRealtime() + 30_000L)
                            DiagnosticLog.event("SPEED_LIMIT_CACHE_ADD", "id=$id areas=${areas.size} storedRoadEntries=${areas.sumOf { area -> area.roads.size }} storedPoints=${areas.sumOf { area -> area.roads.sumOf { road -> road.points.size } }}")
                        }.onFailure {
                            if (it !is InterruptedException) failures = (failures + 1).coerceAtMost(6)
                            val delay = if (it is OverpassRoadProvider.ThrottledException) 15 * 60_000L else (60_000L shl (failures - 1).coerceIn(0, 1))
                            retryAt = maxOf(retryAt, SystemClock.elapsedRealtime() + delay)
                            DiagnosticLog.event("SPEED_LIMIT_FETCH_ERROR", "id=$id retryMs=$delay error=${it.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
        val covered = areas.filter { it.contains(p) }
        if (covered.isEmpty()) {
            uncoveredFixes++
            reportState("no_cached_coverage")
            candidate = null
            retainOrClear(now)
            return
        }
        coveredFixes++
        if (matching) return
        matching = true
        val speed = location.speed.toDouble().takeIf { location.hasSpeed() && it.isFinite() && it >= 0 }
        val bearing = location.bearing.toDouble().takeIf { location.hasBearing() && it.isFinite() && speed != null && speed >= 2 }
        val accuracy = location.accuracy.toDouble()
        matcher.execute {
            val match = runCatching {
                SpeedLimitRoads.match(p, accuracy, bearing, covered.flatMap { it.roads }.distinctBy { it.id })
            }.getOrNull()
            synchronized(this) {
                if (active && generation == epoch) {
                    matching = false
                    if ((projected || attachedViews > 0) && fix == lastFixMs) {
                        if (match == null || match.mph == null) {
                            candidate = null
                            if (match != null && unknownCandidateId == match.id) {
                                confirmed = null
                                reading = null
                                lastConfirmedMs = -1L
                            } else retainOrClear(SystemClock.elapsedRealtime())
                            unknownCandidateId = match?.id
                            reportState(if (match == null) "no_unique_road_match" else "no_usable_limit")
                        } else {
                            unknownCandidateId = null
                            // Adjacent ways carrying the same explicit limit do not need to blink.
                            val sameLimit = confirmed?.mph == match.mph && fix - lastConfirmedMs in 0L..5000L
                            if (sameLimit || match == candidate) {
                                confirmed = match
                                lastConfirmedMs = fix
                                val limit = match.mph.roundToInt()
                                reading = Reading(limit, speed?.let { v -> v * 2.2369362920544 - limit }, fix)
                                matchedFixes++
                                reportState("valid", limit)
                            } else {
                                retainOrClear(SystemClock.elapsedRealtime())
                                reportState("confirming")
                            }
                            candidate = match
                        }
                    }
                }
            }
        }
    }
}
