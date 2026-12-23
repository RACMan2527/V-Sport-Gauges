package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PollingEffectivenessTest {
    private val pid = "0c,0"
    private val scope = PollingEffectivenessMonitor.Scope(1L,setOf(pid),setOf(pid))
    private val monitor = PollingEffectivenessMonitor()
    private var now = 0L
    private var total = PollingEffectivenessMonitor.Counters(0,0.0,0,0)

    /** 20-second qualified window, using only synthetic cumulative counters.
     * 3-second setting settle; no reads or changes to a real scheduler. */
    private fun window(period: Long, fresh: Long, reads: Long, s: PollingEffectivenessMonitor.Scope = scope) {
        repeat(4) {
            monitor.observe(now,s,period,true) { mapOf(pid to total) }
            now+=1000
        }
        repeat(20) { i ->
            val deltaFresh = (i+1)*fresh/20 - i*fresh/20
            val deltaReads = (i+1)*reads/20 - i*reads/20
            total = PollingEffectivenessMonitor.Counters(total.intervals+deltaFresh,
                total.sourceMs+deltaFresh*105.0,total.attempts+deltaReads,total.responses+deltaReads)
            monitor.observe(now,s,period,true) { mapOf(pid to total) }
            now+=1000
        }
    }

    @Test fun barsRepresentCountsAndUnavailableIsNotZeroPercent() {
        assertEquals(100.0,pidHealthPercent(true,16,16)!!,0.001)
        assertEquals(6.25,pidHealthPercent(true,1,16)!!,0.001)
        assertEquals(0.0,pidHealthPercent(true,0,16)!!,0.001)
        assertNull(pidHealthPercent(false,16,16))
        assertNull(pidHealthPercent(true,0,0))
    }

    @Test fun capturesOnlyMeasuredPlateauAndRecommendsLongestTestedRate() {
        window(50,192,400)
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().capturePercent)
        window(100,190,194)
        val best=monitor.latest()
        assertEquals(PollingEffectivenessMonitor.Mode.OPTIMAL,best.mode)
        assertEquals(100L,best.recommendedMs!!)
        assertEquals(100.0*190/192,best.capturePercent!!,0.001)
        assertEquals(20000.0/194,best.actualMs!!,0.001)
        assertEquals(105.0,best.observedSourceMs!!,0.001)
        window(125,160,160)
        assertEquals(PollingEffectivenessMonitor.Mode.TOO_SLOW,monitor.latest().mode)
        assertEquals(100L,monitor.latest().recommendedMs!!)
        window(50,192,400)
        assertEquals(PollingEffectivenessMonitor.Mode.TOO_FAST,monitor.latest().mode)
    }

    @Test fun noCalibrationAcrossDifferentDemandOrDisconnectedSession() {
        window(50,192,400)
        window(100,190,194)
        monitor.observe(now,null,100,false) { error("must not sample") }
        assertNull(monitor.latest().recommendedMs)
        window(100,190,194,scope.copy(session=2))
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().capturePercent)
    }

    @Test fun stationaryOrInterruptedWindowCannotBecomeBenchmark() {
        window(100,190,194)
        monitor.observe(now,scope,50,false) { error("must not sample") }
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().actualMs)
        assertNull(monitor.latest().recommendedMs)
    }
}
