package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class RollingMpgTest(private val smoothDisplay: Boolean) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "smoothDisplay={0}")
        fun modes() = listOf(arrayOf(false), arrayOf(true))
    }
    private fun RollingMpg.add(ms: Long, miles: Double, gallons: Double,
                               stationary: Boolean = false, fresh: Boolean = true) =
        observe(ms, miles, fresh, gallons, stationary)

    @Test fun progressivelyFillsWindowAndUsesDistanceOverFuel() {
        val r = RollingMpg(smoothDisplay)
        r.add(0, 0.0, 0.0, stationary = true)
        assertEquals(0.0, r.value(0)!!, 0.0)
        for (i in 1..30) {
            r.add(i * 2000L, i / 30.0, i / 600.0)
            assertEquals(20.0, r.value(i * 2000L)!!, 0.000001)
        }
        assertNull(r.value(71_000L))
    }

    @Test fun stationaryClearsDrivingWindowAndResumesFromLatestAnchor() {
        val r = RollingMpg(smoothDisplay)
        for (i in 0..30) r.add(i * 2000L, i / 30.0, i / 600.0)
        assertEquals(20.0, r.value(60_000L)!!, 0.000001)
        r.add(62_000L, 1.0, 0.0504, stationary = true, fresh = false)
        assertEquals(0.0, r.value(62_000L)!!, 0.0)
        for (i in 2..30) {
            val now = 60_000L + i * 2000L
            r.add(now, 1.0, 0.05 + i * 0.0004, stationary = true, fresh = false)
            assertEquals(0.0, r.value(now)!!, 0.0)
        }
        r.add(122_000L, 1.02, 0.063)
        assertEquals(20.0, r.value(122_000L)!!, 0.000001)
        r.add(124_000L, 1.05, 0.064)
        assertEquals(25.0, r.value(124_000L)!!, 0.000001)
    }

    @Test fun shortStopAlsoDiscardsPreviousDrivingEconomy() {
        val r = RollingMpg(smoothDisplay)
        r.add(0, 0.0, 0.0, stationary = true)
        r.add(2000, 0.02, 0.002)
        assertEquals(10.0, r.value(2000)!!, 0.000001)
        r.add(4000, 0.02, 0.003, stationary = true, fresh = false)
        assertEquals(0.0, r.value(4000)!!, 0.0)
        r.add(6000, 0.05, 0.004)
        assertEquals(30.0, r.value(6000)!!, 0.000001)
    }

    @Test fun startupIdleWithPriorTripDistanceRebasesOnFirstMovement() {
        val r = RollingMpg(smoothDisplay)
        for (i in 0..30) r.add(i * 2000L, 20.0, i * 0.0004, stationary = true, fresh = false)
        assertEquals(0.0, r.value(60_000L)!!, 0.0)
        r.observe(62_000L, 0.01, true, 0.013, false, 2.0)
        assertEquals(0.01 / (0.013 - 0.012), r.value(62_000L)!!, 0.000001)
    }

    @Test fun staleDistanceWhileMovingOrMissingFuelIsUnavailable() {
        val r = RollingMpg(smoothDisplay)
        r.add(0, 0.0, 0.0, stationary = true)
        r.add(2000, 0.02, 0.001)
        assertEquals(20.0, r.value(2000)!!, 0.000001)
        r.add(4000, 0.02, 0.002, fresh = false)
        assertNull(r.value(4000))
        r.observe(6000, 0.02, false, null, true)
        assertNull(r.value(6000))
        r.add(8000, 0.02, 0.003, stationary = true, fresh = false)
        assertEquals(0.0, r.value(8000)!!, 0.0)
    }

    @Test fun rejectsChangedStaleDistanceAndImplausibleFuel() {
        val r = RollingMpg(smoothDisplay)
        r.add(0, 0.0, 0.0, stationary = true)
        r.add(2000, 0.1, 0.001, stationary = true, fresh = false)
        assertNull(r.value(2000))
        r.add(4000, 0.0, 20.0, stationary = true)
        assertNull(r.value(4000))
    }

    @Test fun rejectsZeroFuelWhileMovingAndResetsOnGapOrCounterReset() {
        val r = RollingMpg(smoothDisplay)
        r.add(0, 0.0, 0.0)
        r.add(2000, 0.02, 0.0)
        assertNull(r.value(2000))
        r.add(4000, 0.04, 0.002)
        assertEquals(20.0, r.value(4000)!!, 0.000001)
        r.add(6000, 0.0, 0.0)
        assertNull(r.value(6000))
        r.add(8000, 0.02, 0.001)
        assertEquals(20.0, r.value(8000)!!, 0.000001)
        r.add(20_000, 0.1, 0.005)
        assertNull(r.value(20_000))
        r.clear()
        assertNull(r.value(20_001))
    }

    @Test fun interpolatesWindowBoundary() {
        val r = RollingMpg(smoothDisplay)
        for (i in 0..21) r.add(i * 3000L, i * 0.05, i * 0.0025)
        r.add(65_000L, 1.15, 0.06)
        assertEquals((1.15 - 0.05 * 5 / 3) / (0.06 - 0.0025 * 5 / 3),
            r.value(65_000L)!!, 0.000001)
    }
}
