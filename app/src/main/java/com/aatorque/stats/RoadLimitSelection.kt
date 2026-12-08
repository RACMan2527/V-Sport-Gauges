package com.aatorque.stats

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Both geometries must independently match the fix and align locally before comparison.
 * This is a conservative proximity/heading screen, not a cross-provider road-ID mapping.
 */
internal object RoadLimitSelection {
    data class Decision(val match: SpeedLimitRoads.Match?, val osmSelected: Boolean,
        val disagreement: Boolean, val reason: String)
    fun comparable(a: SpeedLimitRoads.Match, b: SpeedLimitRoads.Match): Boolean {
        val p = a.snapped ?: return false
        val q = b.snapped ?: return false
        val x = a.heading ?: return false
        val y = b.heading ?: return false
        val angle = abs((x-y+540)%360-180)
        return SpeedLimitRoads.distance(p,q) <= 8.0 && min(angle,180-angle) <= 25.0
    }
    fun select(state: SpeedLimitRoads.Match?, osm: SpeedLimitRoads.Match?): Decision {
        val a = state?.mph
        val b = osm?.mph
        if (a == null && b == null) return Decision(osm ?: state, osm != null, false, "unknown")
        if (a == null) return Decision(osm, true, false, "osm_only")
        if (b == null) return Decision(state, false, false, "state_only")
        if (!comparable(requireNotNull(state), requireNotNull(osm)))
            return Decision(state, false, false, "geometry_not_comparable")
        if (a.roundToInt() == b.roundToInt()) return Decision(state, false, false, "agree")
        return Decision(if (b < a) osm else state, b < a, true, if (b < a) "disagree_osm_lower" else "disagree_state_lower")
    }
}
