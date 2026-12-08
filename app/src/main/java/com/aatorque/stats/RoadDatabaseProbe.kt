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
        "MD" to Reference(38.333119, -75.093288)
    )

    enum class Outcome { BASELINE_MATCH, MATCH_UNBASELINED, BASELINE_CHANGED, NO_MATCH }

    data class Verification(
        val lat: Double, val lon: Double, val mph: Int?, val baselineMph: Int?,
        val outcome: Outcome, val checkedAt: Long, val reason: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("lat", lat).put("lon", lon)
            .put("postedMph", mph ?: JSONObject.NULL)
            .put("baselineMph", baselineMph ?: JSONObject.NULL)
            .put("outcome", outcome.name).put("checkedAt", checkedAt).put("reason", reason)
    }

    fun coordinates(state: String): String? = references[state]?.let {
        String.format(Locale.US, "%.6f, %.6f", it.lat, it.lon)
    }

    /** A diagnostic, not a publication gate. A real speed change or ambiguity at one point
     * must not invalidate an otherwise structurally valid statewide archive.
     */
    fun verify(context: Context, state: String, trigger: String): Verification? {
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
        val recordId = match?.id?.ushr(32)
        val part = match?.id?.and(0xffffffffL)
        fun ms(ns: Long) = String.format(Locale.US, "%.3f", ns / 1_000_000.0)
        DiagnosticLog.event("ROAD_DATABASE_REFERENCE_LOOKUP",
            "state=$state trigger=$trigger lat=${reference.lat} lon=${reference.lon} " +
            "accuracyM=5 bearing=unknown outcome=$outcome reason=${result.reason} " +
            "postedMph=${mph ?: "-"} baselineMph=${reference.baselineMph ?: "-"} " +
            "recordId=${recordId ?: "-"} part=${part ?: "-"} candidates=${result.candidates} " +
            "retrievalMs=${ms(result.retrievalNs)} decodeMs=${ms(result.decodeNs)} matchMs=${ms(result.matchNs)}")
        return Verification(reference.lat, reference.lon, mph, reference.baselineMph,
            outcome, System.currentTimeMillis(), result.reason)
    }
}
