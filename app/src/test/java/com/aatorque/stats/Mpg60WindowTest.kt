package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class Mpg60WindowTest {
    private fun RollingMpg.add(ms: Long, miles: Double, fuel: Double) =
        observe(ms, miles, true, fuel, false)

    @Test fun steadyRateSeedsWithoutPretendingToHaveSixtySecondsOfHistory() {
        val r = RollingMpg(smoothDisplay = true)
        r.add(0, 0.0, 0.0)
        assertNull(r.value(100))
        r.add(2000, 0.02, 0.001)
        for (ms in 2000L..3900L step 100L) {
            assertEquals(20.0, r.value(ms)!!, 1e-8)
        }
        // First four measured seconds are weighted by actual gallons, not an
        // arithmetic average of two MPG readings.
        r.add(4000, 0.04, 0.005)
        assertEquals(8.0, r.value(4000)!!, 1e-8)
    }

    @Test fun eachTenthSecondExpiresAnOldSlotAndHoldsLatestRate() {
        val r = RollingMpg(smoothDisplay = true)
        r.add(0, 0.0, 0.0)
        for (i in 1..29) r.add(i * 2000L, i * 0.02, i * 0.001)
        r.add(60_000, 0.60, 0.033) // newest 2 s = 5 MPG, oldest = 20 MPG
        val measured = 0.60 / 0.033
        assertEquals(measured, r.value(60_000)!!, 1e-8)
        assertEquals(measured, r.value(60_099)!!, 1e-8)
        for (i in 1..19) {
            val expected = 0.60 / (0.033 + i * (0.004 - 0.001) / 20)
            assertEquals(expected, r.value(60_000L + i * 100L)!!, 1e-8)
        }
        // Reading more than once or skipping display ticks cannot double count.
        assertEquals(r.value(61_900)!!, r.value(61_999)!!, 1e-8)
        // New counters reconcile the provisional hold, rather than integrating
        // those projected values as additional fuel.
        r.add(62_000, 0.62, 0.034)
        assertEquals(0.60 / 0.033, r.value(62_000)!!, 1e-8)
    }

    @Test fun irregularTicksAndRingWrapRetainSixtySeconds() {
        val r = RollingMpg(smoothDisplay = true)
        r.add(17, 0.0, 0.0)
        // At constant distance rate, unequal measurement periods yield the
        // same efficiency. This wraps the ring repeatedly.
        for (i in 1..150) {
            val dt = i * 2137L
            r.add(17 + dt, dt * 0.00001, dt * 0.0000005)
            assertEquals(20.0, r.value(17 + dt + 700)!!, 1e-7)
        }
    }

    @Test fun staleInvalidAndStationaryObservationsNeverKeepProjecting() {
        val r = RollingMpg(smoothDisplay = true)
        r.add(0, 0.0, 0.0)
        r.add(2000, 0.02, 0.001)
        assertNull(r.value(12_001))
        r.observe(4000, 0.04, false, 0.002, false)
        assertNull(r.value(4100))
        r.observe(6000, 0.04, true, 0.003, true)
        assertEquals(0.0, r.value(6100)!!, 0.0)
        r.add(8000, 0.06, 0.004)
        assertEquals(20.0, r.value(8100)!!, 1e-8)
        r.clear()
        assertNull(r.value(8200))
    }

    @Test fun fuelCutCannotLeaveAResidualDenominatorAfterWindowExpires() {
        val r = RollingMpg(smoothDisplay = true)
        r.add(0, 0.0, 0.0)
        r.add(2000, 0.02, 0.001)
        for (i in 2..31) r.add(i * 2000L, i * 0.02, 0.001)
        assertNull(r.value(62_000))
        assertNull(r.value(62_100))
    }
}
