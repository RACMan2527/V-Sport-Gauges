package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AcquisitionThroughputTest {
    private val wall = 1_800_000_000_000L
    @Test fun countsAllReadsAndDeduplicatesPhysicalUpdatesAcrossOwners() {
        val m = AcquisitionThroughput()
        m.connection(true, 0, wall)
        for (i in 1..9) {
            val now = i * 1000L
            for (owner in listOf("foreground", "background", "core", "apl", "fuel", "minimum")) {
                m.read(now, m.session(), owner, 2, 0.4)
                m.observe(now, wall + now, "0c,0", wall + now, true, owner)
                m.observe(now, wall + now, "ff1205,0", wall + now, true, owner)
            }
        }
        val s = m.summary(10_000)
        assertEquals(10.8, s.rate!!, 0.001)
        assertEquals(0.9, s.freshRate!!, 0.001)
        assertEquals(0.4, s.responseMs!!, 0.001)
    }
    @Test fun zeroAfterWindowAndNoDoubleCountOfOldToken() {
        val m = AcquisitionThroughput()
        m.connection(true, 0, wall)
        m.observe(1000, wall + 1000, "0c,0", 10, true, "core")
        m.observe(2000, wall + 2000, "0c,0", 11, true, "core")
        assertEquals(0.5, m.summary(2000).freshRate!!, 0.001)
        m.observe(13000, wall + 13000, "0c,0", 11, true, "foreground")
        assertEquals(0.0, m.summary(13000).freshRate!!, 0.001)
        m.connection(false, 14000, 0)
        assertNull(m.summary(14000).freshRate)
    }
    @Test fun rejectsSuspectAndPriorSessionAndCountsSimultaneousDifferentPids() {
        val m = AcquisitionThroughput()
        m.connection(true, 0, wall)
        val old = m.session()
        m.connection(false, 100, 0)
        m.connection(true, 200, wall + 200)
        m.read(500, old, "fuel", 1, 1.0)
        m.observe(500, wall + 500, "0c,0", wall, true, "core")
        m.observe(500, wall + 500, "0c,0", wall + 500, false, "core")
        m.observe(500, wall + 500, "0c,0", wall + 500, true, "core")
        m.observe(500, wall + 500, "221c1b,-318725782", wall + 500, true, "apl")
        val s = m.summary(1200)
        assertEquals(0.0, s.rate!!, 0.001)
        assertEquals(2.0, s.freshRate!!, 0.001)
    }
}
