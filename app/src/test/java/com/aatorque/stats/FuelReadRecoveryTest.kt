package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class FuelReadRecoveryTest {
    private val wall = 1797172858699L
    @Test fun retriesMissingFuelOnlyAtBoundedCadence() {
        val r = FuelReadRecovery()
        assertTrue(r.due("ff1205,0", 0.0, 0, 1000, wall, 15000))
        assertFalse(r.due("ff1205,0", 0.0, 0, 3000, wall, 15000))
        assertTrue(r.due("ff1271,0", 0.0, 0, 3000, wall, 15000))
        assertTrue(r.due("ff1205,0", 0.0, 0, 11000, wall, 15000))
        assertFalse(r.due("ff1204,0", 0.0, 0, 11000, wall, 15000))
        r.reset()
        assertTrue(r.due("ff1205,0", 0.0, 0, 12000, wall, 15000))
    }
    @Test fun neverAcceptsUnverifiedFuel() {
        assertFalse(FuelReadRecovery.usable(0.0, 0, 0, wall, 15000))
        assertFalse(FuelReadRecovery.usable(0.2, wall-1, wall, wall, 15000))
        assertFalse(FuelReadRecovery.usable(0.2, wall-16000, wall-16000, wall, 15000))
        assertFalse(FuelReadRecovery.usable(Double.NaN, wall, wall, wall, 15000))
        assertFalse(FuelReadRecovery.usable(Float.MAX_VALUE.toDouble(), wall, wall, wall, 15000))
        assertTrue(FuelReadRecovery.usable(0.2, wall, wall, wall, 15000))
        assertTrue(FuelReadRecovery.usable(0.0, wall, wall, wall, 15000))
    }
    @Test fun agedFuelResponseIsValidButNotOperationallyFresh() {
        val old = wall - 16_000L
        assertTrue(FuelReadRecovery.validResponse(0.2, old, old, wall))
        assertFalse(FuelReadRecovery.usable(0.2, old, old, wall, 15_000L))
        assertFalse(FuelReadRecovery.validResponse(0.2, old, old + 1L, wall))
    }
    @Test fun validCumulativeZeroDoesNotRequestRecovery() {
        val r = FuelReadRecovery()
        assertFalse(r.due("ff1271,0", 0.0, wall, 1000, wall, 15000))
        assertFalse(r.due("ff1205,0", 20.0, wall, 1000, wall, 15000))
    }
}
