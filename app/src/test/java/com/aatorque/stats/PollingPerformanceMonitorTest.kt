package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PollingPerformanceMonitorTest {
    @Test fun thresholds() {
        val m = PollingPerformanceMonitor.Companion
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(100.0))
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(120.0))
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, m.mode(98.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE, m.mode(97.9))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE, m.mode(95.0))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW, m.mode(90.0))
        assertEquals(PollingPerformanceMonitor.Mode.RED, m.mode(89.9))
        assertEquals(PollingPerformanceMonitor.Mode.RED, m.mode(60.0))
    }
    @Test fun fasterThanConfiguredTargetIsCappedAt100() {
        val monitor = PollingPerformanceMonitor()
        val epoch = monitor.generation()
        for (i in 0..800) {
            val now = i * 50L
            monitor.record(epoch, 0, now, now + 1, 100, 1, true)
        }
        assertEquals(100.0, monitor.snapshot().percent!!, 0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN, monitor.snapshot().mode)
    }

    @Test fun normalFixedDelayOverheadIsBoundedAtAllSettings() {
        val m=PollingPerformanceMonitor.Companion
        assertEquals(55.0,m.targetMs(50.0),0.001)
        assertEquals(110.0,m.targetMs(100.0),0.001)
        assertEquals(120.0,m.targetMs(110.0),0.001)
        assertEquals(510.0,m.targetMs(500.0),0.001)
        assertEquals(100.0,m.efficiency(110.0,116.0),0.001)
        assertEquals(100.0,m.efficiency(50.0,55.0),0.001)
        assertEquals(30.0,m.efficiency(110.0,400.0),0.001)
        val monitor=PollingPerformanceMonitor()
        val epoch=monitor.generation()
        for(i in 0..400) {
            val t=i*116L
            monitor.record(epoch,0,t,t+6,110,1,true)
        }
        assertEquals(100.0,monitor.snapshot().percent!!,0.01)
        assertEquals(116.0,monitor.snapshot().actualMs,0.01)
        assertEquals(120.0,monitor.snapshot().expectedMs,0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,monitor.snapshot().mode)
    }

    @Test fun configuredTargetIsNeverRebased() {
        val monitor = PollingPerformanceMonitor()
        val epoch = monitor.generation()
        var t = 0L
        while (t < 50_000L) {
            monitor.record(epoch, 0, t, t + 25, 100, 20, true)
            t += 125
        }
        assertEquals(PollingPerformanceMonitor.Mode.RED, monitor.snapshot().mode)
        assertEquals(88.0, monitor.snapshot().percent!!, 0.01)
        while (t < 90_000L) {
            monitor.record(epoch, 0, t, t + 100, 100, 90, true)
            t += 250
        }
        assertEquals(PollingPerformanceMonitor.Mode.RED, monitor.snapshot().mode)
        assertEquals(44.0, monitor.snapshot().percent!!, 0.01)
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
