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
    private var fetching = false
    private var matching = false
    private var retryAt = 0L
    private var failures = 0
    private var candidate: SpeedLimitRoads.Match? = null
    private var confirmed: SpeedLimitRoads.Match? = null
    private var lastFixMs = -1L

    data class Reading(val postedMph: Int, val deltaMph: Double?, val fixMs: Long)
    @Volatile private var reading: Reading? = null

    @JvmStatic fun current(): Reading? = reading?.takeIf {
        SystemClock.elapsedRealtime() - it.fixMs in 0L..3500L
    }

    @JvmStatic @Synchronized fun startSession() {
        if (active) return
        active = true
        generation++
    }

    @JvmStatic @Synchronized fun endSession() {
        active = false
        generation++
        areas.clear()
        fetching = false
        matching = false
        retryAt = 0
        failures = 0
        candidate = null
        confirmed = null
        lastFixMs = -1
        reading = null
    }

    @JvmStatic @Synchronized fun observe(location: Location) {
        if (!active) return
        val fix = location.elapsedRealtimeNanos / 1_000_000L
        val now = SystemClock.elapsedRealtime()
        if (fix <= lastFixMs || now - fix !in 0L..3500L) return
        lastFixMs = fix
        if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy > 20f) {
            candidate = null
            confirmed = null
            reading = null
            return
        }
        val p = SpeedLimitRoads.Point(location.latitude, location.longitude)
        val epoch = generation
        if (!fetching && now >= retryAt && areas.none { it.contains(p, 0.20) }) {
            fetching = true
            network.execute {
                val result = runCatching { provider.fetch(p) }
                synchronized(this) {
                    if (active && generation == epoch) {
                        fetching = false
                        result.onSuccess {
                            areas.add(it)
                            // Bound memory on unusually long trips; recent areas stay reusable.
                            if (areas.size > 24) areas.removeAt(0)
                            failures = 0
                            retryAt = 0
                            DiagnosticLog.event("SPEED_LIMIT_FETCH", "roads=${it.roads.size}")
                        }.onFailure {
                            failures = (failures + 1).coerceAtMost(6)
                            retryAt = SystemClock.elapsedRealtime() + (15_000L shl (failures - 1))
                            DiagnosticLog.event("SPEED_LIMIT_FETCH_ERROR", it.javaClass.simpleName)
                        }
                    }
                }
            }
        }
        val covered = areas.filter { it.contains(p) }
        if (covered.isEmpty()) {
            candidate = null
            confirmed = null
            reading = null
            return
        }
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
                    if (fix == lastFixMs) {
                        if (match == null || match.mph == null) {
                            candidate = null
                            confirmed = null
                            reading = null
                        } else {
                            if (match == candidate) confirmed = match
                            else if (match != confirmed) confirmed = null
                            candidate = match
                            val limit = confirmed?.mph?.roundToInt()
                            reading = limit?.let { Reading(it, speed?.let { v -> v * 2.2369362920544 - limit }, fix) }
                        }
                    }
                }
            }
        }
    }
}
