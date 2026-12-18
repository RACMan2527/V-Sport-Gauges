package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NormalizedPidMonitorTest {
    private val wall=1_800_000_000_000L
    private val fast="test-fast,0"
    private val slow="test-slow,0"
    private fun read(m:NormalizedPidMonitor,id:String,t:Long,token:Long=t,valid:Boolean=true,owner:String="foreground") {
        m.request(1,arrayOf(id),owner,t)
        m.observe(1,id,wall+token,valid,t,wall+t,5000)
    }
    @Test fun independentCadenceAndEqualWeights() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast,slow))
        for(t in 100L..30_000L step 100L) {
            read(m,fast,t)
            if(t%500L==0L) read(m,slow,t)
        }
        val h=m.snapshot(30_000,setOf(fast,slow))
        assertEquals(2,h.active)
        assertEquals(2,h.intervalScored)
        assertEquals(100.0,h.efficiency!!,0.01)
        assertEquals(100.0,h.fresh!!+h.cached!!+h.bad!!,0.001)
        assertEquals(fast,h.fastest!!.id)
        assertEquals(100.0,h.fastest.referenceMs!!,0.01)
        assertEquals(500.0,h.rows.first{it.id==slow}.referenceMs!!,0.01)
        for(t in 30_100L..60_000L step 100L) {
            read(m,fast,t)
            if(t%500L==0L) read(m,slow,t,valid=false)
        }
        val damaged=m.snapshot(60_000,setOf(fast,slow))
        assertEquals(50.0,damaged.efficiency!!,0.01)
        assertEquals(50.0,damaged.bad!!,1.0)
    }
    @Test fun duplicateTokensDoNotIncreaseFreshRateAndSettingsRelearnReference() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        for(t in 100L..30_000L step 100L) {
            read(m,fast,t)
            read(m,fast,t+1,t,owner="apl")
            m.task(1,fast,"slot",t,95)
        }
        val h=m.snapshot(30_100,setOf(fast))
        assertEquals(1,h.active)
        assertEquals(100.0,h.fastest!!.referenceMs!!,0.01)
        assertEquals(100.0,h.fastest.actualMs!!,0.01)
        m.settingChanged(30_200)
        val learning=m.snapshot(30_201,setOf(fast))
        assertNull(learning.efficiency)
        assertNull(learning.fastest)
        for(t in 30_400L..60_400L step 200L) read(m,fast,t)
        val slower=m.snapshot(60_400,setOf(fast))
        assertEquals(200.0,slower.fastest!!.referenceMs!!,0.01)
        assertEquals(100.0,slower.efficiency!!,0.1)
    }
    @Test fun ignoresPriorSessionAndDoesNotAlarmWhenEngineOff() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        m.request(0,arrayOf(slow),"apl",10)
        assertEquals(0,m.snapshot(1000).active)
        m.operating(2000,false,emptySet())
        read(m,fast,3000,valid=false,owner="runtime_diagnostic")
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,m.snapshot(10_000).mode)
        m.reset(2,false,11_000,0)
        assertNull(m.snapshot(12_000).efficiency)
    }
    @Test fun timestampReferenceDoesNotLearnPollingArrivalJitter() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        for(i in 1L..300L) {
            val source=i*100
            val arrival=source+(3-i%4)*20
            read(m,fast,arrival,source)
        }
        val h=m.snapshot(30_100,setOf(fast))
        assertEquals(100.0,h.fastest!!.referenceMs!!,0.01)
        assertTrue(h.efficiency!! >= 98.0)
    }
    @Test fun deliberateSlowerPollingDoesNotCreateRedAlarmButRealStallsDo() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        // 110 ms configured, approximately 116 ms actual, source updates at 100 ms.
        for(t in 116L..30_000L step 116L) {
            read(m,fast,t,t/100*100)
            m.task(1,fast,"slot",t,110)
            if(t in 25_000L..25_115L) m.snapshot(t,setOf(fast))
        }
        val h=m.snapshot(30_000,setOf(fast))
        assertEquals(100.0,h.fastest!!.referenceMs!!,0.01)
        assertEquals(116.0,h.fastest.actualMs!!,0.01)
        assertEquals(110.0,h.fastest.delayMs!!,0.01)
        assertTrue(h.efficiency!! in 94.0..96.0)
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW,h.pollingMode)
        for(t in 30_044L..33_872L step 116L) {
            read(m,fast,t,t/100*100)
            m.task(1,fast,"slot",t,110)
        }
        val healthy=m.snapshot(34_000,setOf(fast))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW,healthy.mode)
        // A stall at the same configured delay is not normalized away.
        for(t in 34_400L..64_400L step 400L) {
            read(m,fast,t,t/100*100)
            m.task(1,fast,"slot",t,110)
        }
        val slow=m.snapshot(64_400,setOf(fast))
        assertTrue(slow.efficiency!! < 40.0)
        val stalled=m.snapshot(67_500,setOf(fast))
        assertEquals(PollingPerformanceMonitor.Mode.RED,stalled.mode)
        assertEquals(PollingPerformanceMonitor.Mode.RED,stalled.pollingMode)
    }
    @Test fun sustainedFaultOverridesHealthyAggregate() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast,slow))
        for(t in 100L..30_000L step 100L) {
            read(m,fast,t)
            if(t%500L==0L) read(m,slow,t)
        }
        m.snapshot(30_000,setOf(fast,slow))
        for(t in 30_100L..40_000L step 100L) {
            read(m,fast,t)
            if(t%500L==0L) read(m,slow,t,valid=false)
            if(t%1000L==0L) m.snapshot(t,setOf(fast,slow))
        }
        val h=m.snapshot(40_000,setOf(fast,slow))
        assertTrue(h.rows.first{it.id==slow}.badForMs >= 5000L)
        assertEquals(PollingPerformanceMonitor.Mode.RED,h.mode)
    }
    @Test fun shortCadenceImprovementDoesNotRatchetReference() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(slow))
        for(t in 400L..30_000L step 400) read(m,slow,t)
        assertEquals(400.0,m.snapshot(30_000,setOf(slow)).fastest!!.referenceMs!!,0.01)
        for(t in 30_300L..60_000L step 300) read(m,slow,t)
        assertEquals(400.0,m.snapshot(60_000,setOf(slow)).fastest!!.referenceMs!!,0.01)
        for(t in 60_400L..90_000L step 400) read(m,slow,t)
        val recovered=m.snapshot(90_000,setOf(slow))
        assertEquals(400.0,recovered.fastest!!.referenceMs!!,0.01)
        assertEquals(100.0,recovered.efficiency!!,0.01)
        for(window in 1..3) {
            val start=90_000L+(window-1)*30_000L
            for(t in start+300..start+30_000 step 300) read(m,slow,t)
            val h=m.snapshot(start+30_000,setOf(slow))
            assertEquals(if(window<3) 400.0 else 300.0,h.fastest!!.referenceMs!!,0.01)
        }
    }
    @Test fun deliveryFaultDoesNotChangeHealthyPollingDial() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast,slow))
        for(t in 100L..40_000L step 100) {
            read(m,fast,t)
            m.task(1,fast,"slot",t,100)
            if(t%500L==0L) read(m,slow,t,valid=t<=30_000L)
            if(t%1000L==0L) m.snapshot(t,setOf(fast,slow))
        }
        val h=m.snapshot(40_000,setOf(fast,slow))
        assertEquals(100.0,h.pollingEfficiency!!,0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,h.pollingMode)
        assertEquals(PollingPerformanceMonitor.Mode.RED,h.mode)
        assertEquals("sustained_pid_fault",h.deliveryReason)
    }
    @Test fun alarmBandsAreExact() {
        val mode=NormalizedPidMonitor.Companion::mode
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,mode(98.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE,mode(97.99))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW,mode(94.99))
        assertEquals(PollingPerformanceMonitor.Mode.RED,mode(89.99))
    }
}
