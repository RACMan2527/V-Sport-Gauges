package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RollingMpgTest {
    @Test fun requiresFullWindowAndUsesDistanceOverFuel() {
        val r = RollingMpg()
        for (i in 0..29) r.add(i * 2000L, i / 30.0, i / 600.0)
        assertNull(r.value(58_000L))
        r.add(60_000L, 1.0, 0.05)
        assertEquals(20.0, r.value(60_000L)!!, 0.000001)
        assertNull(r.value(71_000L))
    }
    @Test fun includesIdleAndRejectsZeroFuel() {
        val r = RollingMpg()
        for (i in 0..30) r.add(i * 2000L, 0.0, i / 600.0)
        assertEquals(0.0, r.value(60_000L)!!, 0.0)
        r.clear()
        for (i in 0..30) r.add(i * 2000L, i / 30.0, 0.0)
        assertNull(r.value(60_000L))
    }
    @Test fun resetsAfterGapOrCounterReset() {
        val r = RollingMpg()
        for (i in 0..30) r.add(i * 2000L, i / 30.0, i / 600.0)
        r.add(62_000L, 0.0, 0.0)
        assertNull(r.value(62_000L))
        for (i in 1..30) r.add(62_000L + i * 2000L, i / 30.0, i / 600.0)
        assertEquals(20.0, r.value(122_000L)!!, 0.000001)
        r.add(140_000L, 2.0, 0.1)
        assertNull(r.value(140_000L))
    }
    @Test fun interpolatesWindowBoundary() {
        val r = RollingMpg()
        for (i in 0..21) r.add(i * 3000L, i * 0.05, i * 0.0025)
        r.add(65_000L, 1.15, 0.06)
        assertEquals((1.15 - 0.05 * 5 / 3) / (0.06 - 0.0025 * 5 / 3),
            r.value(65_000L)!!, 0.000001)
    }
}
