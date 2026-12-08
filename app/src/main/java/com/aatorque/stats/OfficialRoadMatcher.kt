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
        val candidates: Int = 0, val attempted: Boolean = false)

    fun lookup(p: SpeedLimitRoads.Point, accuracy: Double, bearing: Double?, previousId: Long?): Result {
        // Generous Delaware envelope, solely to avoid disk reads far outside the provider area.
        // Road geometry, not this rectangle, determines whether a match is usable.
        if (p.lat !in 38.35..39.95 || p.lon !in -75.90..-74.90)
            return Result(null, "outside_provider_area")
        if (!RoadDataSettings.enabled(app, "DE")) return Result(null, "disabled")
        if (!RoadDataStorage.hasAccess() || !PublicDocuments.hasFolderAccess(app) ||
            RoadDataStatus.current().bytes <= 0) return Result(null, "database_unavailable")
        return lookupState("DE", p, accuracy, bearing, previousId)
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
                retrieval, decode, SystemClock.elapsedRealtimeNanos()-matching, count, true)
        } catch (e: Exception) {
            Result(null, "error_${e.javaClass.simpleName}",
                if (retrieval > 0) retrieval else SystemClock.elapsedRealtimeNanos()-start,
                decode, candidates = count, attempted = true)
        }
    }
}
