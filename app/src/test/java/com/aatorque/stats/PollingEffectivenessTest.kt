package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PollingEffectivenessTest {
    private val pid = "0c,0"
    private val scope = PollingEffectivenessMonitor.Scope(1L,setOf(pid),setOf(pid))
    private val monitor = PollingEffectivenessMonitor()
    private var now = 0L
    private var total = PollingEffectivenessMonitor.Counters(0,0.0,0,0)

    private var load = PollingEffectivenessMonitor.AcquisitionCounters(1,0,0,0,0,0,0)
    /** 20-second qualified window, using only synthetic cumulative counters.
     * 3-second setting settle; no reads or changes to a real scheduler. */
    private fun window(period: Long, fresh: Long, reads: Long, s: PollingEffectivenessMonitor.Scope = scope, samplePid: String = pid,
        failuresPerSecond: Long = 0, deferredPerSecond: Long = 0, expiredPerSecond: Long = 0, gap: Boolean = false) {
        repeat(4) {
            monitor.observe(now,s,period,true,if(s.native) load else null) { mapOf(samplePid to total) }
            now+=1000
        }
        repeat(20) { i ->
            val deltaFresh = (i+1)*fresh/20 - i*fresh/20
            val deltaReads = (i+1)*reads/20 - i*reads/20
            if (s.native) load = load.copy(requests=load.requests+100,failures=load.failures+failuresPerSecond,
                frames=load.frames+5,deferred=load.deferred+deferredPerSecond,
                expired=load.expired+expiredPerSecond,fuelGaps=load.fuelGaps+if(gap && i == 0) 1 else 0)
            total = PollingEffectivenessMonitor.Counters(total.intervals+deltaFresh,
                total.sourceMs+deltaFresh*105.0,total.attempts+deltaReads,total.responses+deltaReads)
            monitor.observe(now,s,period,true,if(s.native) load else null) { mapOf(samplePid to total) }
            now+=1000
        }
    }

    @Test fun timingIsAvailableWithOneSettingWithoutClaimingCapture() {
        window(75,190,253)
        val snapshot = monitor.latest()
        assertNull(snapshot.capturePercent)
        assertNull(snapshot.recommendedMs)
        assertEquals(pid,snapshot.timingReferencePid)
        val timing = snapshot.timing!!
        assertEquals(105.0 - 20000.0/253,timing.headroomMs,0.001)
        assertEquals(100.0 * (20000.0/253) / 105.0,timing.overlapPercent,0.001)
    }

    @Test fun timingUsesCurrentPidWhenComparisonReferenceIsUnavailable() {
        val other = "0d,0"
        val both = scope.copy(ids = setOf(pid,other))
        window(50,192,400,both)
        window(100,100,194,both,other)
        val snapshot = monitor.latest()
        assertEquals(pid,snapshot.referencePid)
        assertEquals(other,snapshot.timingReferencePid)
        assertNotNull(snapshot.timing)
        assertNull(snapshot.capturePercent)
        assertNull(snapshot.recommendedMs)
    }

    @Test fun timingHandlesHeadroomOverrunEqualityAndInvalidInput() {
        val logged = PollingTimingBalance.from(79.11583011583012,100.3219512195122)!!
        assertEquals(21.20612110368208,logged.headroomMs,0.001)
        assertEquals(78.862,logged.overlapPercent,0.01)
        val over = PollingTimingBalance.from(125.0,100.0)!!
        assertEquals(-25.0,over.headroomMs,0.001)
        assertEquals(80.0,over.overlapPercent,0.001)
        val equal = PollingTimingBalance.from(100.0,100.0)!!
        assertEquals(0.0,equal.headroomMs,0.001)
        assertEquals(100.0,equal.overlapPercent,0.001)
        assertNull(PollingTimingBalance.from(null,100.0))
        assertNull(PollingTimingBalance.from(100.0,null))
        assertNull(PollingTimingBalance.from(0.0,100.0))
        assertNull(PollingTimingBalance.from(100.0,Double.NaN))
        assertNull(PollingTimingBalance.from(Double.POSITIVE_INFINITY,100.0))
    }

    @Test fun barsRepresentCountsAndUnavailableIsNotZeroPercent() {
        assertEquals(100.0,pidHealthPercent(true,16,16)!!,0.001)
        assertEquals(6.25,pidHealthPercent(true,1,16)!!,0.001)
        assertEquals(0.0,pidHealthPercent(true,0,16)!!,0.001)
        assertNull(pidHealthPercent(false,16,16))
        assertNull(pidHealthPercent(true,0,0))
    }

    @Test fun capturesOnlyMeasuredPlateauAndRecommendsFastestSustainableRate() {
        window(50,192,400)
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().capturePercent)
        window(100,190,194)
        val best=monitor.latest()
        assertEquals(PollingEffectivenessMonitor.Mode.OPTIMAL,best.mode)
        assertEquals(50L,best.recommendedMs!!)
        assertEquals(100.0*190/192,best.capturePercent!!,0.001)
        assertEquals(20000.0/194,best.actualMs!!,0.001)
        assertEquals(105.0,best.observedSourceMs!!,0.001)
        window(125,160,160)
        assertEquals(PollingEffectivenessMonitor.Mode.TOO_SLOW,monitor.latest().mode)
        assertEquals(50L,monitor.latest().recommendedMs!!)
        window(50,192,400)
        assertEquals(PollingEffectivenessMonitor.Mode.OPTIMAL,monitor.latest().mode)
        assertEquals(50L,monitor.latest().recommendedMs!!)
    }

    @Test fun noCalibrationAcrossDifferentDemandOrDisconnectedSession() {
        window(50,192,400)
        window(100,190,194)
        monitor.observe(now,null,100,false) { error("must not sample") }
        assertEquals(50L,monitor.latest().recommendedMs!!)
        assertTrue(monitor.latest().recommendationPrior)
        assertNull(monitor.latest().timing)
        window(100,190,194,scope.copy(session=2))
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().capturePercent)
    }

    @Test fun priorAdviceSurvivesManualChangeButNotSourceChange() {
        window(50,192,400)
        window(90,190,222)
        monitor.observe(now,scope,70,true) { error("settling") }
        assertEquals(50L,monitor.latest().recommendedMs!!)
        assertTrue(monitor.latest().recommendationPrior)
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().actualMs)
        monitor.observe(now,scope.copy(native=true),70,true) { error("settling") }
        assertNull(monitor.latest().recommendedMs)
    }

    @Test fun genuineSchedulerOverrunCanBeTooFast() {
        window(50,192,250) // actual 80ms, materially misses 50ms target
        window(100,190,200)
        window(50,192,250)
        assertEquals(PollingEffectivenessMonitor.Mode.TOO_FAST,monitor.latest().mode)
    }

    @Test fun nativeRecommendationRequiresRealAcquisitionHeadroom() {
        val native = scope.copy(native=true)
        window(100,190,200,native)
        window(50,192,400,native,failuresPerSecond=4)
        assertEquals(100L,monitor.latest().recommendedMs!!)
        assertEquals(PollingEffectivenessMonitor.Mode.TOO_FAST,monitor.latest().mode)
        window(60,192,333,native,deferredPerSecond=10)
        assertEquals(100L,monitor.latest().recommendedMs!!)
        window(70,192,285,native,expiredPerSecond=2)
        assertEquals(100L,monitor.latest().recommendedMs!!)
        window(80,192,250,native,gap=true)
        assertEquals(100L,monitor.latest().recommendedMs!!)
        window(50,192,400,native)
        assertEquals(50L,monitor.latest().recommendedMs!!)
    }

    @Test fun stationaryOrInterruptedWindowCannotBecomeBenchmark() {
        window(100,190,194)
        monitor.observe(now,scope,50,false) { error("must not sample") }
        assertEquals(PollingEffectivenessMonitor.Mode.LEARNING,monitor.latest().mode)
        assertNull(monitor.latest().actualMs)
        assertNull(monitor.latest().recommendedMs)
    }
}
