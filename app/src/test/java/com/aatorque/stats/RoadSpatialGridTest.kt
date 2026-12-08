package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RoadSpatialGridTest {
    @Test fun touchingBoxesShareCell() {
        val road = RoadSpatialGrid.cells(38.70, -75.20, 38.72, -75.18)!!.toSet()
        val query = RoadSpatialGrid.cells(38.72, -75.18, 38.73, -75.17)!!.toSet()
        assertTrue(road.intersect(query).isNotEmpty())
    }

    @Test fun wideRoadUsesOverflow() {
        assertNull(RoadSpatialGrid.cells(38.0, -76.0, 40.0, -74.0))
    }

    @Test fun gridKeysAreUniqueAtWorldEdges() {
        val east = RoadSpatialGrid.cells(0.0, 180.0, 0.0, 180.0)!!.single()
        val west = RoadSpatialGrid.cells(0.01, -180.0, 0.01, -180.0)!!.single()
        assertNotEquals(east, west)
        assertTrue(east >= 0 && west >= 0)
    }
}
