package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PollingPerformanceMonitorTest {
    @Test fun thresholds() {
        val m = PollingPerformanceMonitor.Companion
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(100.0))
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(120.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE, m.mode(90.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE, m.mode(81.0))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW, m.mode(80.0))
        assertEquals(PollingPerformanceMonitor.Mode.RED, m.mode(60.0))
    }
    @Test fun fixedDelayBaselineAndDegradation() {
        val monitor = PollingPerformanceMonitor()
        val epoch = monitor.generation()
        var t = 0L
        while (t < 50_000L) {
            monitor.record(epoch, 0, t, t + 25, 100, 20, true)
            t += 125
        }
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, monitor.snapshot().mode)
        assertEquals(100.0, monitor.snapshot().percent!!, 0.01)
        while (t < 90_000L) {
            monitor.record(epoch, 0, t, t + 100, 100, 90, true)
            t += 250
        }
        assertEquals(PollingPerformanceMonitor.Mode.RED, monitor.snapshot().mode)
        assertEquals(50.0, monitor.snapshot().percent!!, 0.01)
        while (t < 130_000L) {
            monitor.record(epoch, 0, t, t + 25, 100, 20, true)
            t += 125
        }
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, monitor.snapshot().mode)
        monitor.reset()
        monitor.record(epoch, 0, t, t + 25, 100, 20, true)
        assertNull(monitor.snapshot().percent)
    }
}
