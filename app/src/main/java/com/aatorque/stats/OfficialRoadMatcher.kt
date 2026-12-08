package com.aatorque.stats

import android.content.Context
import android.os.SystemClock
import kotlin.math.cos
import kotlin.math.max

/** Common state database geometry adapter; all work runs on the existing matcher executor. */
internal class OfficialRoadMatcher(context: Context) {
    private val app = context.applicationContext
    private val store = RoadDatabaseStore(app)
    data class Result(val match: SpeedLimitRoads.Match?, val reason: String,
        val retrievalNs: Long = 0, val decodeNs: Long = 0, val matchNs: Long = 0,
        val candidates: Int = 0, val attempted: Boolean = false, val state: String? = null, val recordUpdated: String? = null)

    fun lookup(p: SpeedLimitRoads.Point, accuracy: Double, bearing: Double?,
               previousId: Long?, previousState: String? = null): Result {
        // Envelopes are disk-read gates, not state boundaries. In their overlap,
        // independently qualify each provider and do not force an ambiguous state choice.
        val nearbyStates = buildList {
            if (p.lat in 38.35..39.95 && p.lon in -75.90..-74.90) add("DE")
            if (p.lat in 39.65..42.55 && p.lon in -80.65..-74.50) add("PA")
            if (p.lat in 37.85..39.80 && p.lon in -79.60..-74.90) add("MD")
        }
        if (nearbyStates.isEmpty()) return Result(null, "outside_provider_area")
        val enabled = nearbyStates.filter { RoadDataSettings.enabled(app, it) }
        if (enabled.isEmpty()) return Result(null, "disabled")
        if (!RoadDataStorage.hasAccess() || !PublicDocuments.hasFolderAccess(app))
            return Result(null, "database_unavailable")
        val ready = enabled.filter { RoadDataStatus.current(it).bytes > 0 }
        if (ready.isEmpty()) return Result(null, "database_unavailable")
        val results = ready.map { code ->
            lookupState(code, p, accuracy, bearing, previousId.takeIf { previousState == code })
                .copy(state = code)
        }
        if (results.size == 1) return results.first()
        val matches = results.filter { it.match?.mph != null }
        val selected = when {
            matches.size == 1 -> matches.first()
            matches.size > 1 && matches.all { it.match?.mph == matches.first().match?.mph } ->
                matches.minByOrNull { it.match?.snapped?.let { snap -> SpeedLimitRoads.distance(p, snap) }
                    ?: Double.MAX_VALUE }
            else -> null
        }
        return Result(selected?.match, selected?.reason ?: if (matches.size > 1)
            "state_boundary_ambiguous" else "ambiguous_or_no_match",
            results.sumOf { it.retrievalNs }, results.sumOf { it.decodeNs },
            results.sumOf { it.matchNs }, results.sumOf { it.candidates },
            results.any { it.attempted }, selected?.state ?: ready.joinToString("+"), selected?.recordUpdated)
    }

    /** Shared indexed lookup used by live matching and offline database validation.
     * Caller chooses state and checks eligibility; the probe must not depend on live GPS,
     * provider enablement, or a previously published status snapshot.
     */
    internal fun lookupState(state: String, p: SpeedLimitRoads.Point, accuracy: Double,
                             bearing: Double? = null, previousId: Long? = null): Result {
        val radius = max(12.0, accuracy + 5.0) + 1.0
        val dy = radius / 111195.0
        val dx = dy / cos(Math.toRadians(p.lat))
        val start = SystemClock.elapsedRealtimeNanos()
        var retrieval = 0L
        var decode = 0L
        var count = 0
        return try {
            val segments = store.nearby(state, RoadDatabaseStore.Bounds(p.lat-dy,p.lon-dx,p.lat+dy,p.lon+dx))
            retrieval = SystemClock.elapsedRealtimeNanos() - start
            if (segments == null) return Result(null, "lookup_unavailable", retrieval, attempted = true)
            count = segments.size
            if (segments.isEmpty()) return Result(null, "no_candidates", retrieval, attempted = true)
            val decoding = SystemClock.elapsedRealtimeNanos()
            val roads = segments.map { segment ->
                // Raw provider direction is preserved; do not infer one-way travel restrictions
                // without verified provider semantics.
                val id = (segment.recordId shl 32) or (segment.part.toLong() and 0xffffffffL)
                SpeedLimitRoads.Road(id, RoadGeometry.decode(segment.geometry),
                    "${segment.mph} mph", null, null, false, null)
            }
            decode = SystemClock.elapsedRealtimeNanos() - decoding
            val matching = SystemClock.elapsedRealtimeNanos()
            val match = SpeedLimitRoads.match(p, accuracy, bearing, roads, previousId)
            Result(match, if (match?.mph != null) "official_match" else "ambiguous_or_no_match",
                retrieval, decode, SystemClock.elapsedRealtimeNanos()-matching, count, true,
                state, segments.firstOrNull { segment ->
                    ((segment.recordId shl 32) or (segment.part.toLong() and 0xffffffffL)) == match?.id
                }?.updated)
        } catch (e: Exception) {
            Result(null, "error_${e.javaClass.simpleName}",
                if (retrieval > 0) retrieval else SystemClock.elapsedRealtimeNanos()-start,
                decode, candidates = count, attempted = true)
        }
    }
}
