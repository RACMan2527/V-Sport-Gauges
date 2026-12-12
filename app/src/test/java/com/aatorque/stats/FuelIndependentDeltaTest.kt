package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FuelIndependentDeltaTest {
    @Test fun timeAdvancesWithoutDistance() {
        assertEquals(60.0, FuelIndependentDelta.advance(120.0, 180.0, 1000L, 61000L, 1.0, 30.0)!!, 0.0)
    }
    @Test fun distanceUsesOwnElapsedInterval() {
        assertEquals(1.0, FuelIndependentDelta.advance(10.0, 11.0, 1000L, 61000L, 0.05, 30.0)!!, 0.0)
    }
    @Test fun negativeResetAndImplausibleAdvanceAreHeld() {
        assertNull(FuelIndependentDelta.advance(120.0, 1.0, 1000L, 3000L, 1.0, 30.0))
        assertNull(FuelIndependentDelta.advance(120.0, 1000.0, 1000L, 3000L, 1.0, 30.0))
    }
    @Test fun duplicateDoesNotAddAgain() {
        assertEquals(0.0, FuelIndependentDelta.advance(10.0, 10.0, 1000L, 3000L, 0.05, 30.0)!!, 0.0)
    }
}
