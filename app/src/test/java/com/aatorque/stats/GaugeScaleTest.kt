package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class GaugeScaleTest {
    @Test fun defaultRoundLabels() {
        assertEquals(listOf(0, 5, 10), GaugeScale.labelIndices(11, 3))
    }
    @Test fun defaultHorizontalLabels() {
        assertEquals(listOf(0, 2, 4, 6, 8, 10), GaugeScale.labelIndices(11, 6))
    }
    @Test fun zeroCrossingRequiresOddAlignedLabels() {
        assertEquals(listOf(3, 11), GaugeScale.labelCounts(11, true))
        assertEquals(listOf(0, 5, 10, 15, 20), GaugeScale.labelIndices(21, 5, true))
    }
    @Test fun asymmetricZeroCrossing() {
        assertEquals(0.5, GaugeScale.fraction(0.0, -50.0, 100.0), 1e-9)
        assertEquals(0.25, GaugeScale.fraction(-25.0, -50.0, 100.0), 1e-9)
        assertEquals(0.75, GaugeScale.fraction(50.0, -50.0, 100.0), 1e-9)
        for (i in 0..20) {
            val f = i / 20.0
            assertEquals(f, GaugeScale.fraction(GaugeScale.valueAt(f, -50.0, 100.0), -50.0, 100.0), 1e-9)
        }
    }
}
