package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AcquisitionThroughputTest {
    private val wall = 1_800_000_000_000L
    @Test fun countsAllActualReadsAndMeasuresBatchLatencyOnce() {
        val m = AcquisitionThroughput()
        m.connection(true, 0, wall)
        for (i in 1..9) {
            val now = i * 1000L
            for (owner in listOf("foreground", "background", "core", "apl", "fuel", "minimum"))
                m.read(now, m.session(), owner, 2, 0.4)
        }
        val s = m.summary(10_000)
        assertEquals(10.8, s.rate!!, 0.001)
        assertNull(s.freshRate)
        assertEquals(0.4, s.responseMs!!, 0.001)
    }
    @Test fun countsFailedCallLatencyButNotFailedPidDelivery() {
        val m = AcquisitionThroughput()
        m.connection(true, 0, wall)
        m.read(1000, m.session(), "core", 2, 0.4)
        m.read(2000, m.session(), "core", 0, 1.6)
        assertEquals(1.0, m.summary(2000).rate!!, 0.001)
        assertEquals(1.0, m.summary(2000).responseMs!!, 0.001)
        assertEquals(0.0, m.summary(13000).rate!!, 0.001)
        m.connection(false, 14000, 0)
        assertNull(m.summary(14000).rate)
    }
    @Test fun rejectsPreviousConnection() {
        val m = AcquisitionThroughput()
        m.connection(true, 0, wall)
        val old = m.session()
        m.connection(false, 100, 0)
        m.connection(true, 200, wall + 200)
        m.read(500, old, "fuel", 1, 1.0)
        assertEquals(0.0, m.summary(1200).rate!!, 0.001)
        assertNull(m.summary(1200).responseMs)
    }
}
