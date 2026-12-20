package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class StationaryDistanceHoldTest {
    private val epoch = 1_800_000_000_000L
    private val token = epoch + 1000L
    private val km = 17.0
    private val reading = TripSnapshot.Reading(km, token)
    private val miles = km * 0.621371192

    @Test fun fiveMinutesStoppedKeepsOriginalTokenAndZeroMileage() {
        val hold = StationaryDistanceHold()
        assertNull(hold.observe(epoch, 1000L, epoch + 1000L, true, km, token, reading))
        for (now in 3000L..301_000L step 2000L) {
            val cached = hold.observe(epoch, now, epoch + now, true, km, token, null)
            assertEquals(reading, cached)
            assertTrue(StationaryDistanceHold.matchesAccountedMiles(cached, true, false, miles))
            assertEquals(0.0, FuelIndependentDelta.advance(miles, cached!!.value * 0.621371192,
                epoch + now - 2000L, epoch + now, 0.05, 30.0)!!, 0.0)
        }
    }

    @Test fun newSessionOrLongGapCannotCarryOldHold() {
        val hold = StationaryDistanceHold()
        hold.observe(epoch, 1000L, epoch + 1000L, true, km, token, reading)
        assertNull(hold.observe(epoch, 12_000L, epoch + 12_000L, true, km, token, null))
        hold.observe(epoch, 13_000L, epoch + 13_000L, true, km, token, reading)
        assertNull(hold.observe(epoch + 14_000L, 15_000L, epoch + 15_000L, true, km, token, null))
    }

    @Test fun movingOrUnknownDisarmsAndRequiresQualifiedReadingAgain() {
        val hold = StationaryDistanceHold()
        hold.observe(epoch, 1000L, epoch + 1000L, true, km, token, reading)
        assertNull(hold.observe(epoch, 3000L, epoch + 3000L, false, km, token, null))
        assertNull(hold.observe(epoch, 5000L, epoch + 5000L, true, km, token, null))
        val updated = TripSnapshot.Reading(17.2, epoch + 6000L)
        hold.observe(epoch, 6000L, epoch + 6000L, true, updated.value, updated.token, updated)
        assertEquals(updated, hold.observe(epoch, 8000L, epoch + 8000L, true,
            updated.value, updated.token, null))
    }

    @Test fun changedValueOrMissingResponseCannotBeHeld() {
        val hold = StationaryDistanceHold()
        hold.observe(epoch, 1000L, epoch + 1000L, true, km, token, reading)
        assertNull(hold.observe(epoch, 3000L, epoch + 3000L, true, km + 0.1, token, null))
        assertNull(hold.observe(epoch, 5000L, epoch + 5000L, true, km, token, null))
        hold.observe(epoch, 6000L, epoch + 6000L, true, km, token, reading)
        assertNull(hold.observe(epoch, 8000L, epoch + 8000L, true, null, 0L, null))
    }

    @Test fun heldDistanceCannotSeedOrResetOrAdvanceTrip() {
        assertFalse(StationaryDistanceHold.matchesAccountedMiles(reading, false, false, miles))
        assertFalse(StationaryDistanceHold.matchesAccountedMiles(reading, true, true, miles))
        assertFalse(StationaryDistanceHold.matchesAccountedMiles(reading, true, false, miles - 0.1))
        assertFalse(StationaryDistanceHold.matchesAccountedMiles(reading, true, false, Double.NaN))
        assertTrue(StationaryDistanceHold.matchesAccountedMiles(reading, true, false, miles))
    }
}
