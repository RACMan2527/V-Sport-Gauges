package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RoadCachePolicyTest {
    private val day = 86_400_000L
    private val now = 100 * day
    private fun area(age: Long, south: Double = 38.0, roads: Boolean = true) =
        OverpassRoadProvider.Area(south, -76.0, south + 0.1, -75.9,
            if (roads) listOf(SpeedLimitRoads.Road(1L,
                listOf(SpeedLimitRoads.Point(south,-76.0), SpeedLimitRoads.Point(south+0.01,-75.99)),
                "45 mph", null, null, false, null, 0, false, false)) else emptyList(), now-age)

    @Test fun ageTriggersRefreshButNeverExpiry() {
        assertTrue(RoadCachePolicy.isFresh(now-day+1,now))
        assertFalse(RoadCachePolicy.isFresh(now-day,now))
        assertFalse(RoadCachePolicy.isFresh(now-30*day,now))
        assertFalse(RoadCachePolicy.isFresh(now+day,now))
        val old = area(30*day)
        assertEquals(listOf(old), RoadCachePolicy.bounded(listOf(old)))
    }

    @Test fun successfulReplacementReplacesOnlyCoveredAreas() {
        val old = area(30*day)
        val other = area(60*day, 39.0)
        val fresh = area(0)
        assertEquals(listOf(other,fresh), RoadCachePolicy.replace(listOf(other,old),fresh))
    }

    @Test fun emptyReplacementCannotEvictOldCoverage() {
        val old = listOf(area(30*day))
        try {
            RoadCachePolicy.replace(old,area(0,roads=false))
            fail("Empty download must be rejected")
        } catch (_: IllegalArgumentException) {
            assertEquals(1,old.size)
            assertEquals(now-30*day,old.single().downloadedAt)
        }
    }

    @Test fun capacityStillBounded() {
        val all = (0..24).map { area((30L-it)*day, 30.0+it*0.2) }
        assertEquals(all.takeLast(24),RoadCachePolicy.bounded(all))
    }
}
