package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RoadSourceUsageTest {
    @Test fun fullBarCountsOneActualSourcePerFixAndResets() {
        val usage = RoadSourceUsage()
        assertNull(usage.snapshot().agreementPercent)
        usage.record(1L, RoadSourceUsage.Kind.AGREED)
        usage.record(2L, RoadSourceUsage.Kind.OSM)
        usage.record(3L, RoadSourceUsage.Kind.STATE)
        usage.record(4L, RoadSourceUsage.Kind.ASSUMED)
        usage.record(5L, RoadSourceUsage.Kind.AGREED)
        usage.record(5L, RoadSourceUsage.Kind.STATE)
        usage.record(2L, RoadSourceUsage.Kind.STATE)
        val snapshot = usage.snapshot()
        assertEquals(listOf(2L, 1L, 1L, 1L), snapshot.counts)
        assertEquals(5L, snapshot.total)
        assertEquals(40.0, snapshot.agreementPercent!!, 0.0)
        usage.reset()
        assertEquals(0L, usage.snapshot().total)
        assertNull(usage.snapshot().agreementPercent)
        usage.record(1L, RoadSourceUsage.Kind.STATE)
        assertEquals(0.0, usage.snapshot().agreementPercent!!, 0.0)
    }

    @Test fun sourceClassificationUsesSelectedProviderAndAssumedPrecedence() {
        assertEquals(RoadSourceUsage.Kind.AGREED, RoadSourceUsage.classify(false, true, false))
        assertEquals(RoadSourceUsage.Kind.OSM, RoadSourceUsage.classify(false, false, true))
        assertEquals(RoadSourceUsage.Kind.STATE, RoadSourceUsage.classify(false, false, false))
        assertEquals(RoadSourceUsage.Kind.ASSUMED, RoadSourceUsage.classify(true, true, true))
    }
}
