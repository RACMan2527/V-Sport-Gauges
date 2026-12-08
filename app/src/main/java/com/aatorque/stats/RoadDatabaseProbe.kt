package com.aatorque.stats

import android.content.Context
import java.util.Locale

/** Fixed user-supplied diagnostic coordinates, never injected into the real GPS stream. */
internal object RoadDatabaseProbe {
    private data class Reference(val lat: Double, val lon: Double, val baselineMph: Int? = null)
    private val references = mapOf(
        "DE" to Reference(38.607842, -75.063681, 50),
        "PA" to Reference(39.873944, -75.567846),
        "MD" to Reference(38.333119, -75.093288)
    )

    /** A diagnostic, not a publication gate. A real speed change or ambiguity at one point
     * must not invalidate an otherwise structurally valid statewide archive.
     */
    fun verify(context: Context, state: String, trigger: String) {
        val reference = references[state] ?: return
        val result = OfficialRoadMatcher(context).lookupState(state,
            SpeedLimitRoads.Point(reference.lat, reference.lon), accuracy = 5.0)
        val match = result.match
        val mph = match?.mph?.toInt()
        val outcome = when {
            mph == null -> "NO_MATCH"
            reference.baselineMph == null -> "MATCH_UNBASELINED"
            mph == reference.baselineMph -> "BASELINE_MATCH"
            else -> "BASELINE_CHANGED"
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
    }
}
