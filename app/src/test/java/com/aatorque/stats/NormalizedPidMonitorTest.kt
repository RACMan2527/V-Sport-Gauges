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
    @Test fun duplicateTokensDoNotIncreaseFreshRateAndSettingsRetainReference() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        for(t in 100L..20_000L step 100L) {
            read(m,fast,t)
            read(m,fast,t+1,t,owner="apl")
            m.task(1,fast,"slot",t,95)
        }
        val h=m.snapshot(20_100,setOf(fast))
        assertEquals(1,h.active)
        assertEquals(100.0,h.fastest!!.referenceMs!!,0.01)
        assertEquals(100.0,h.fastest.actualMs!!,0.01)
        m.settingChanged(20_200)
        for(t in 20_400L..50_000L step 200L) read(m,fast,t)
        val slower=m.snapshot(50_000,setOf(fast))
        assertEquals(100.0,slower.fastest!!.referenceMs!!,0.01)
        assertEquals(50.0,slower.efficiency!!,0.1)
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
    @Test fun alarmBandsAreExact() {
        val mode=NormalizedPidMonitor.Companion::mode
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,mode(98.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE,mode(97.99))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW,mode(94.99))
        assertEquals(PollingPerformanceMonitor.Mode.RED,mode(89.99))
    }
}
