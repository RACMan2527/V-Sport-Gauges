package com.aatorque.stats

import android.content.Context
import java.util.Locale
import org.json.JSONObject

/** Fixed user-supplied diagnostic coordinates, never injected into the real GPS stream. */
internal object RoadDatabaseProbe {
    private data class Reference(val lat: Double, val lon: Double, val baselineMph: Int? = null)
    private val references = mapOf(
        "DE" to Reference(38.607842, -75.063681, 50),
        // User-observed 45 mph sign in Street View; imagery date/current limit not independently verified.
        "PA" to Reference(39.873944, -75.567846, 45),
        // Official query returned 35 mph in both records 114299 and 115398;
        // this is a source baseline, not independent posted-sign verification.
        "MD" to Reference(38.333119, -75.093288, 35)
    )

    enum class Outcome { BASELINE_MATCH, MATCH_UNBASELINED, BASELINE_CHANGED, NO_MATCH }

    data class Verification(
        val lat: Double, val lon: Double, val mph: Int?, val baselineMph: Int?,
        val outcome: Outcome, val checkedAt: Long, val reason: String,
        val recordUpdated: String?, val osm: ReferenceOsm, val selectedMph: Int?, val comparison: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("lat", lat).put("lon", lon)
            .put("postedMph", mph ?: JSONObject.NULL)
            .put("baselineMph", baselineMph ?: JSONObject.NULL)
            .put("outcome", outcome.name).put("checkedAt", checkedAt).put("reason", reason)
            .put("recordUpdated", recordUpdated ?: JSONObject.NULL)
            .put("osm", osm.toJson()).put("selectedMph", selectedMph ?: JSONObject.NULL)
            .put("comparison", comparison)
    }

    data class ReferenceOsm(val match: SpeedLimitRoads.Match?, val checkedAt: Long, val status: String) {
        fun toJson() = JSONObject().put("checkedAt", checkedAt).put("status", status)
            .put("mph", match?.mph ?: JSONObject.NULL).put("id", match?.id ?: JSONObject.NULL)
            .put("lat", match?.snapped?.lat ?: JSONObject.NULL)
            .put("lon", match?.snapped?.lon ?: JSONObject.NULL)
            .put("heading", match?.heading ?: JSONObject.NULL)
    }

    private val osmProvider = OverpassRoadProvider()
    private var nextOsmAttempt = 0L
    private fun osmReference(point: SpeedLimitRoads.Point, state: String, previous: JSONObject?,
                             online: Boolean): ReferenceOsm {
        val now = System.currentTimeMillis()
        val old = previous?.optJSONObject("osm")
        val oldTime = old?.optLong("checkedAt") ?: 0L
        val oldMatch = old?.let {
            val mph = it.optDouble("mph")
            val lat = it.optDouble("lat")
            val lon = it.optDouble("lon")
            val heading = it.optDouble("heading")
            if (mph.isFinite() && lat.isFinite() && lon.isFinite() && heading.isFinite())
                SpeedLimitRoads.Match(it.optLong("id"), mph, SpeedLimitRoads.Point(lat,lon), heading)
            else null
        }
        val samePoint = previous?.optDouble("lat") == point.lat &&
            previous?.optDouble("lon") == point.lon
        val oldStatus = old?.optString("status") ?: ""
        if (samePoint && oldTime > 0 && now-oldTime in 0L..86_400_000L &&
            oldStatus in setOf("matched","no_usable_limit"))
            return ReferenceOsm(oldMatch, oldTime, oldStatus)
        if (!online || android.os.SystemClock.elapsedRealtime() < nextOsmAttempt)
            return ReferenceOsm(if (samePoint) oldMatch else null, if (samePoint) oldTime else 0L,
                if (online) "cooldown" else "offline")
        return try {
            val area = osmProvider.fetch(point, "reference-$state-$now", radiusMetres = 250.0) { true }
            val match = SpeedLimitRoads.match(point, 5.0, null, area.roads)
            ReferenceOsm(match?.takeIf { it.mph != null }, now,
                if (match?.mph != null) "matched" else "no_usable_limit")
        } catch (e: Exception) {
            nextOsmAttempt = android.os.SystemClock.elapsedRealtime() +
                if (e is OverpassRoadProvider.ThrottledException) 900_000L else 60_000L
            DiagnosticLog.event("ROAD_DATABASE_REFERENCE_OSM_ERROR", "state=$state error=${e.javaClass.simpleName}")
            ReferenceOsm(if (samePoint) oldMatch else null, if (samePoint) oldTime else 0L, "fetch_failed")
        }
    }

    fun coordinates(state: String): String? = references[state]?.let {
        String.format(Locale.US, "%.6f, %.6f", it.lat, it.lon)
    }

    /** A diagnostic, not a publication gate. A real speed change or ambiguity at one point
     * must not invalidate an otherwise structurally valid statewide archive.
     */
    fun verify(context: Context, state: String, trigger: String,
               previous: JSONObject? = null, online: Boolean = false): Verification? {
        val reference = references[state] ?: return null
        val result = OfficialRoadMatcher(context).lookupState(state,
            SpeedLimitRoads.Point(reference.lat, reference.lon), accuracy = 5.0)
        val match = result.match
        val mph = match?.mph?.toInt()
        val outcome = when {
            mph == null -> Outcome.NO_MATCH
            reference.baselineMph == null -> Outcome.MATCH_UNBASELINED
            mph == reference.baselineMph -> Outcome.BASELINE_MATCH
            else -> Outcome.BASELINE_CHANGED
        }
        val osm = osmReference(SpeedLimitRoads.Point(reference.lat, reference.lon), state, previous, online)
        val decision = RoadLimitSelection.select(match, osm.match)
        val selected = decision.match?.mph?.let { kotlin.math.round(it).toInt() }
        val recordId = match?.id?.ushr(32)
        val part = match?.id?.and(0xffffffffL)
        fun ms(ns: Long) = String.format(Locale.US, "%.3f", ns / 1_000_000.0)
        DiagnosticLog.event("ROAD_DATABASE_REFERENCE_LOOKUP",
            "state=$state trigger=$trigger lat=${reference.lat} lon=${reference.lon} " +
            "accuracyM=5 bearing=unknown outcome=$outcome reason=${result.reason} " +
            "postedMph=${mph ?: "-"} baselineMph=${reference.baselineMph ?: "-"} " +
            "recordId=${recordId ?: "-"} part=${part ?: "-"} candidates=${result.candidates} " +
            "retrievalMs=${ms(result.retrievalNs)} decodeMs=${ms(result.decodeNs)} matchMs=${ms(result.matchNs)} " +
            "recordUpdated=${result.recordUpdated ?: "-"} osmMph=${osm.match?.mph ?: "-"} " +
            "osmStatus=${osm.status} osmCheckedAt=${osm.checkedAt} selectedMph=${selected ?: "-"} comparison=${decision.reason}")
        return Verification(reference.lat, reference.lon, mph, reference.baselineMph,
            outcome, System.currentTimeMillis(), result.reason, result.recordUpdated, osm, selected, decision.reason)
    }
}
