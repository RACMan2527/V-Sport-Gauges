package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class IgnitionDiagnosticsTest {
    @Test fun rawBytesRequireFreshConsistentSessionEvidence() {
        fun read(v: Double?, t: Long = 9000L, after: Long = t) =
            IgnitionDiagnostics.decode(v, t, after, 8000L, 11000L)
        assertEquals("0", read(0.0, 8000L))
        assertEquals("255", read(255.0))
        for (v in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, 3.4028235E38, -1.0, 256.0, 1.5))
            assertEquals("—", read(v))
        assertEquals("—", read(1.0, 9000L, 9001L))
        assertEquals("—", read(2.0, 11001L))
        assertEquals("—", read(1.0, 7999L))
        assertEquals("—", IgnitionDiagnostics.decode(1.0, 7999L, 7999L, 1L, 11000L))
        assertEquals("—", IgnitionDiagnostics.decode(1.0, 9000L, 9000L, 9500L, 11000L))
    }
}
