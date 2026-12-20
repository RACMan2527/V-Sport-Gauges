package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PidValidationOverridesTest {
    private fun upper(pid: String, metadata: Double?, fallback: Double = Double.POSITIVE_INFINITY) =
        PidValidationOverrides.upperBound(pid, metadata, fallback, 1.0)

    @Test fun tripTimePreservesExistingMaximum() {
        assertEquals(100_000_000.0, upper("ff1266,0", 3600.0), 0.0)
        assertEquals(TripSnapshot.TIME_MAX, upper("ff1266,0", null), 0.0)
    }

    @Test fun instantMpgAcceptsLegitimateHighValuesWithinExactLimit() {
        val max = upper("ff1201,0", 100.0)
        assertEquals(1000.0, max, 0.0)
        assertTrue(512.0 <= max)
        assertTrue(1001.0 > max)
        assertEquals(max, upper("ff1201,0", null), 0.0)
    }

    @Test fun unlistedPidsRetainMetadataToleranceAndFallback() {
        assertEquals(101.0, upper("04,0", 100.0), 0.0)
        assertEquals(7000.0, upper("0c,0", null, 7000.0), 0.0)
        assertEquals(101.0, upper("ff1201,1", 100.0), 0.0)
        assertEquals(101.0, upper("ff1205,0", 100.0), 0.0)
        assertTrue(upper("ff1204,0", null).isInfinite())
    }
}
