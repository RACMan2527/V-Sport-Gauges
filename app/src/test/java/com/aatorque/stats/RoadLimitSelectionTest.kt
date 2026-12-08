package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RoadLimitSelectionTest {
    private fun road(mph: Double?, heading: Double = 90.0, lat: Double = 39.0) =
        SpeedLimitRoads.Match(1L, mph, SpeedLimitRoads.Point(lat, -75.0), heading)
    @Test fun choosesLowerOnlyForComparableRoads() {
        val lowerOsm = RoadLimitSelection.select(road(55.0), road(45.0))
        assertEquals(45.0, lowerOsm.match!!.mph!!, 0.0)
        assertTrue(lowerOsm.osmSelected && lowerOsm.disagreement)
        val lowerState = RoadLimitSelection.select(road(35.0), road(45.0))
        assertEquals(35.0, lowerState.match!!.mph!!, 0.0)
        assertTrue(!lowerState.osmSelected && lowerState.disagreement)
        assertFalse(RoadLimitSelection.select(road(45.0), road(45.0)).disagreement)
        assertFalse(RoadLimitSelection.select(road(55.0), road(45.0, 0.0)).disagreement)
        assertFalse(RoadLimitSelection.select(road(55.0), road(45.0, lat=39.001)).disagreement)
    }
    @Test fun missingLimitsAreNotDisagreement() {
        val state = RoadLimitSelection.select(road(45.0), road(null))
        assertEquals("state_only", state.reason)
        assertFalse(state.osmSelected || state.disagreement)
        val osm = RoadLimitSelection.select(road(null), road(45.0))
        assertTrue(osm.osmSelected)
        assertFalse(osm.disagreement)
        assertNull(RoadLimitSelection.select(null, null).match)
    }
}
