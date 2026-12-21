package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NormalizedPidMonitorTest {
    private val wall=1_800_000_000_000L
    private val fast="test-fast,0"
    private val slow="test-slow,0"
    private fun read(m:NormalizedPidMonitor,id:String,t:Long,token:Long=t,valid:Boolean=true,owner:String="foreground") {
        m.request(1,arrayOf(id),owner,t)
        m.response(1,arrayOf(id),true,t)
        m.observe(1,id,wall+token,valid,t,wall+t,5000)
    }
    @Test fun deliveryThresholdsAndMinimalHysteresisAreIndependentOfPolling() {
        val hidden=PollingPerformanceMonitor.Mode.HIDDEN
        val blue=PollingPerformanceMonitor.Mode.BLUE
        val yellow=PollingPerformanceMonitor.Mode.YELLOW
        val red=PollingPerformanceMonitor.Mode.RED
        val m=NormalizedPidMonitor.Companion
        assertEquals(hidden,m.deliveryMode(null))
        assertEquals(hidden,m.deliveryMode(95.0))
        assertEquals(blue,m.deliveryMode(94.99))
        assertEquals(blue,m.deliveryMode(90.0))
        assertEquals(yellow,m.deliveryMode(89.99))
        assertEquals(yellow,m.deliveryMode(80.0))
        assertEquals(red,m.deliveryMode(79.99))
        assertEquals(blue,m.stableDeliveryMode(94.99,hidden))
        assertEquals(yellow,m.stableDeliveryMode(89.99,blue))
        assertEquals(red,m.stableDeliveryMode(79.99,yellow))
        assertEquals(blue,m.stableDeliveryMode(95.49,blue))
        assertEquals(hidden,m.stableDeliveryMode(95.5,blue))
        assertEquals(yellow,m.stableDeliveryMode(90.49,yellow))
        assertEquals(blue,m.stableDeliveryMode(90.5,yellow))
        assertEquals(red,m.stableDeliveryMode(80.49,red))
        assertEquals(yellow,m.stableDeliveryMode(80.5,red))
        assertEquals(blue,m.stableDeliveryMode(95.49,red))
        assertEquals(hidden,m.stableDeliveryMode(95.5,red))
        assertEquals(red,m.stableDeliveryMode(70.0,hidden))
        assertEquals(hidden,m.stableDeliveryMode(null,red))
        assertEquals(blue,m.mode(96.0)) // Global diagnostic scale unchanged.
        assertEquals(red,m.stableMode(85.0,hidden)) // Polling scale unchanged.
    }

    @Test fun minorDeliverySlowdownDoesNotShowWarning() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        for(t in 100L..30_000L step 100L) read(m,fast,t)
        m.snapshot(30_000L,setOf(fast))
        for(t in 30_105L..66_000L step 105L) {
            read(m,fast,t)
            if(t%1000L<105L) m.snapshot(t,setOf(fast))
        }
        val h=m.snapshot(66_000L,setOf(fast))
        assertTrue(h.deliveryAlertEfficiency!! in 95.0..97.99)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,h.mode)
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
        assertEquals(100.0,h.deliveryAlertEfficiency!!,0.01)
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
        assertEquals(50.0,damaged.deliveryAlertEfficiency!!,0.01)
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
        assertEquals(100.0,h.efficiency!!,0.01)
        assertEquals(100.0,h.pollingEfficiency!!,0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,h.pollingMode)
        for(t in 30_044L..33_872L step 116L) {
            read(m,fast,t,t/100*100)
            m.task(1,fast,"slot",t,110)
        }
        val healthy=m.snapshot(34_000,setOf(fast))
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,healthy.mode)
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
    @Test fun respondingExpiredCacheIsNotBadAndDoesNotInventFreshness() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(fast))
        for(t in 100L..30_000L step 100L) {
            m.request(1,arrayOf(fast),"foreground",t)
            m.response(1,arrayOf(fast),true,t)
            m.observe(1,fast,wall+t,true,t,wall+t,5000L)
        }
        val baseline=m.snapshot(30_000L,setOf(fast)).rows.single()
        assertEquals(100.0,baseline.referenceMs!!,0.01)
        for(t in 30_100L..60_100L step 100L) {
            m.request(1,arrayOf(fast),"foreground",t)
            m.response(1,arrayOf(fast),true,t)
            m.observe(1,fast,wall+30_000L,true,t,wall+t,5000L)
        }
        val cached=m.snapshot(60_100L,setOf(fast)).rows.single()
        assertEquals(0.0,cached.bad!!,0.01)
        assertEquals(100.0,cached.cached!!,0.01)
        assertEquals(0.0,cached.fresh!!,0.01)
        assertEquals(0L,cached.badForMs)
        assertTrue(cached.expiredForMs >= 20_000L)
        assertEquals(true,cached.responding)
        assertEquals(0L,cached.responseAgeMs)
        assertEquals(0.0,cached.efficiency!!,0.01)
        // A malformed value can still arrive over a functioning connection.
        m.request(1,arrayOf(fast),"foreground",61_000L)
        m.response(1,arrayOf(fast),true,61_000L)
        m.observe(1,fast,wall+61_000L,false,61_000L,wall+61_000L,5000L)
        val invalid=m.snapshot(62_000L,setOf(fast)).rows.single()
        assertEquals(true,invalid.responding)
        assertTrue(invalid.bad!! > 0.0)
        // A failed read is independently unavailable; it is not a cache hit.
        m.request(1,arrayOf(fast),"foreground",63_000L)
        m.response(1,arrayOf(fast),false,63_000L)
        m.observe(1,fast,0L,false,63_000L,wall+63_000L,5000L)
        val failed=m.snapshot(64_000L,setOf(fast)).rows.single()
        assertEquals(false,failed.responding)
        assertEquals(3000L,failed.responseAgeMs)
        assertTrue(failed.badForMs >= 3000L)
    }
    @Test fun validHeldNonCoreCacheDoesNotLowerDeliveryOrRaiseAlarmAndResumesCleanly() {
        val m=NormalizedPidMonitor()
        val rpm=CorePidInventory.RPM
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(rpm,slow))
        for(t in 100L..30_000L step 100L) {
            read(m,rpm,t,owner="core")
            read(m,slow,t)
        }
        m.snapshot(30_000L,setOf(slow))
        for(t in 30_100L..40_000L step 100L) {
            read(m,rpm,t,owner="core")
            read(m,slow,t,30_000L)
            if(t%1000L==0L) m.snapshot(t,setOf(slow))
        }
        val held=m.snapshot(40_000L,setOf(slow))
        assertEquals(1,held.heldCaches)
        assertTrue(held.rows.single{it.id==slow}.validCacheHeld)
        assertEquals(0.0,held.bad!!,0.001)
        assertTrue(held.cached!!>0.0)
        assertEquals(100.0,held.efficiency!!,0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,held.mode)
        for(t in 40_100L..44_000L step 100L) {
            read(m,rpm,t,owner="core")
            read(m,slow,t)
            if(t%1000L==0L) m.snapshot(t,setOf(slow))
        }
        val resumed=m.snapshot(44_000L,setOf(slow))
        assertEquals(0,resumed.heldCaches)
        assertEquals(100.0,resumed.efficiency!!,0.01)
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,resumed.mode)
    }
    @Test fun coreCacheStillAlarmsEvenWhenNotDisplayedOnGauge() {
        val m=NormalizedPidMonitor()
        val rpm=CorePidInventory.RPM
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(rpm,slow))
        for(t in 100L..30_000L step 100L) {
            read(m,rpm,t,owner="core")
            read(m,slow,t)
        }
        m.snapshot(30_000L,setOf(slow))
        for(t in 30_100L..46_000L step 100L) {
            read(m,rpm,t,30_000L,owner="core")
            read(m,slow,t)
            if(t%1000L==0L) m.snapshot(t,setOf(slow))
        }
        val stalled=m.snapshot(46_000L,setOf(slow))
        val core=stalled.rows.single{it.id==rpm}
        assertFalse(core.validCacheHeld)
        assertTrue(core.alertTracked)
        assertTrue(core.faultForMs>=5000L)
        assertEquals(PollingPerformanceMonitor.Mode.RED,stalled.mode)
        assertEquals("sustained_pid_fault",stalled.deliveryReason)
        assertEquals(0.0,stalled.bad!!,0.001)
    }
    @Test fun lostResponsesCannotRemainExemptAsHeldCache() {
        val m=NormalizedPidMonitor()
        m.reset(1,true,0,wall)
        m.operating(0,true,setOf(slow))
        for(t in 100L..30_000L step 100L) read(m,slow,t)
        m.snapshot(30_000L,setOf(slow))
        for(t in 30_100L..40_000L step 100L) {
            read(m,slow,t,30_000L)
            if(t%1000L==0L) m.snapshot(t,setOf(slow))
        }
        assertTrue(m.snapshot(40_000L,setOf(slow)).rows.single().validCacheHeld)
        for(t in 41_000L..54_000L step 1000L) m.snapshot(t,setOf(slow))
        val outage=m.snapshot(54_000L,setOf(slow))
        assertFalse(outage.rows.single().validCacheHeld)
        assertTrue(outage.rows.single().faultForMs>=5000L)
        assertEquals(PollingPerformanceMonitor.Mode.RED,outage.mode)
    }
    @Test fun alarmBandsAreExact() {
        val mode=NormalizedPidMonitor.Companion::mode
        assertEquals(PollingPerformanceMonitor.Mode.HIDDEN,mode(98.0))
        assertEquals(PollingPerformanceMonitor.Mode.BLUE,mode(97.99))
        assertEquals(PollingPerformanceMonitor.Mode.YELLOW,mode(94.99))
        assertEquals(PollingPerformanceMonitor.Mode.RED,mode(89.99))
    }
}
