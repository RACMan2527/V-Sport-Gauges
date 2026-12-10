package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PollingPerformanceMonitorTest {
    @Test fun thresholds() {
        val m = PollingPerformanceMonitor.Companion
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(100.0))
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(120.0))
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(90.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE, m.mode(89.9))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE, m.mode(81.0))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW, m.mode(80.0))
        assertEquals(PollingPerformanceMonitor.Mode.RED, m.mode(60.0))
    }
    @Test fun fasterThanConfiguredTargetIsNotCapped() {
        val monitor = PollingPerformanceMonitor()
        val epoch = monitor.generation()
        for (i in 0..800) {
            val now = i * 50L
            monitor.record(epoch, 0, now, now + 1, 100, 1, true)
        }
        assertEquals(200.0, monitor.snapshot().percent!!, 0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, monitor.snapshot().mode)
    }

    @Test fun configuredTargetIsNeverRebased() {
        val monitor = PollingPerformanceMonitor()
        val epoch = monitor.generation()
        var t = 0L
        while (t < 50_000L) {
            monitor.record(epoch, 0, t, t + 25, 100, 20, true)
            t += 125
        }
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW, monitor.snapshot().mode)
        assertEquals(80.0, monitor.snapshot().percent!!, 0.01)
        while (t < 90_000L) {
            monitor.record(epoch, 0, t, t + 100, 100, 90, true)
            t += 250
        }
        assertEquals(PollingPerformanceMonitor.Mode.RED, monitor.snapshot().mode)
        assertEquals(40.0, monitor.snapshot().percent!!, 0.01)
        while (t < 130_000L) {
            monitor.record(epoch, 0, t, t + 1, 100, 1, true)
            t += 100
        }
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, monitor.snapshot().mode)
        assertEquals(100.0, monitor.snapshot().percent!!, 0.01)
        monitor.reset()
        monitor.record(epoch, 0, t, t + 25, 100, 20, true)
        assertNull(monitor.snapshot().percent)
    }
    @Test fun connectedPollingIsMeasuredUntilDisconnect() {
        val monitor = PollingPerformanceMonitor()
        val epoch = monitor.generation()
        for (i in 0..400) {
            val now = i * 100L
            monitor.record(epoch, 0, now, now + 1, 100, 1, connected = true)
        }
        assertEquals(100.0, monitor.snapshot().percent!!, 0.01)
        monitor.record(epoch, 0, 40_100, 40_101, 100, 1, connected = false)
        assertNull(monitor.snapshot().percent)
        monitor.record(epoch, 0, 40_200, 40_201, 100, 1, connected = true)
        assertNull(monitor.snapshot().percent)
    }
}
