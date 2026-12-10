package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class GaugeRequestDiagnosticsTest {
    @Test fun combinesOwnersAndDeduplicatesDistinctSourceTokens() {
        val a = GaugeRequestDiagnostics()
        val b = GaugeRequestDiagnostics()
        val wall = 1_800_000_000_000L
        for (i in 0..99) {
            val now = i * 100L
            val token = wall + now
            a.record(now, token, "0c,0", 0.4, true, token, true)
            b.record(now, token, "0c,0", 0.6, true, token, true)
        }
        val result = GaugeRequestDiagnostics.combine(listOf(a.window(10_000), b.window(10_000)))
        assertEquals(20.0, result.rate!!, 0.001)
        assertEquals(0.5, result.responseMs!!, 0.001)
        assertEquals(100.0, result.sourceIntervalMs!!, 0.001)
    }
    @Test fun excludesCalculatedAndRepeatedTokensFromSourceCadence() {
        val a = GaugeRequestDiagnostics()
        val wall = 1_800_000_000_000L
        a.record(0, wall, "0c,0", 0.5, true, wall, true)
        a.record(100, wall + 100, "0c,0", 0.5, true, wall, true)
        a.record(100, wall + 100, "ff1001,0", 0.5, true, wall + 100, true)
        a.record(200, wall + 200, "ff1001,0", 0.5, true, wall + 200, true)
        assertNull(GaugeRequestDiagnostics.combine(listOf(a.window(300))).sourceIntervalMs)
        a.record(300, wall + 300, "0c,0", 0.5, true, wall + 300, true)
        assertEquals(300.0, GaugeRequestDiagnostics.combine(listOf(a.window(400))).sourceIntervalMs!!, 0.001)
        assertNull(GaugeRequestDiagnostics.combine(listOf(a.window(11_000))).sourceIntervalMs)
        a.clear()
        assertNull(GaugeRequestDiagnostics.combine(listOf(a.window(11_000))).rate)
    }
    @Test fun measuresCombinedPhysicalSourceCadenceRatherThanPerPidCadence() {
        val a = GaugeRequestDiagnostics()
        val wall = 1_800_000_000_000L
        for (i in 0..19) {
            val now = i * 20L
            val pid = if (i % 2 == 0) "0c,0" else "0d,0"
            a.record(now, wall + now, pid, 0.4, true, wall + now, true)
            a.record(now, wall + now, pid, 0.4, true, wall + now, true)
        }
        val result = GaugeRequestDiagnostics.combine(listOf(a.window(400)))
        assertEquals(20.0, result.sourceIntervalMs!!, 0.001)
        assertEquals(50.0, result.freshRate!!, 0.001)
        assertEquals(100.0, result.rate!!, 0.001)
    }
}
