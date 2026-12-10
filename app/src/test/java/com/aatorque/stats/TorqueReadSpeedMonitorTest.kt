package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class TorqueReadSpeedMonitorTest {
    @Test fun averagesReportedRateAndConvertsToEquivalentInterval() {
        val m = TorqueReadSpeedMonitor()
        m.record(0, 40.0)
        m.record(1000, 60.0)
        assertEquals(20.0, m.intervalMs(1000)!!, 0.001)
        m.record(2000, 0.0)
        m.record(3000, Double.NaN)
        m.record(4000, null)
        assertEquals(20.0, m.intervalMs(4000)!!, 0.001)
        assertEquals(1000.0 / 60.0, m.intervalMs(10_000)!!, 0.001)
        assertNull(m.intervalMs(11_000))
    }
    @Test fun clearsOnConnectionChange() {
        val m = TorqueReadSpeedMonitor()
        m.record(0, 50.0)
        m.clear()
        assertNull(m.intervalMs(100))
    }
}
