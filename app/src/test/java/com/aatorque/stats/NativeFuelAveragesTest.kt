package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NativeFuelAveragesTest {
    @Test fun independentWeightedCoverageSurvivesRecoveryAndClearsOnReset() {
        val averages = NativeFuelAverages()
        fun direct(rate: Double, at: Long) = NativeFuelRate.direct(rate,at)
        fun maf(rate: Double, at: Long) = NativeFuelRate.Sample(rate,at,NativeFuelRate.Source.ESTIMATED_MAF_0110)
        averages.observe(direct(10.0,1000),maf(20.0,1000),1000)
        averages.observe(direct(20.0,2000),maf(20.0,2000),2000)
        averages.observe(direct(20.0,2000),maf(30.0,2500),2500)
        assertEquals(15.0,averages.snapshot().ecu.litersPerHour!!,1e-9)
        assertEquals(1500L,averages.snapshot().maf.coveredMs)
        averages.observe(null,maf(30.0,3500),3500)
        averages.breakCoverage()
        averages.observe(direct(30.0,10000),maf(40.0,10000),10000)
        averages.observe(direct(30.0,10500),maf(40.0,10500),10500)
        assertEquals(20.0,averages.snapshot().ecu.litersPerHour!!,1e-9)
        assertEquals(1500L,averages.snapshot().ecu.coveredMs)
        assertEquals(3000L,averages.snapshot().maf.coveredMs)
        assertEquals((20.0*1000+25.0*500+30.0*1000+40.0*500)/3000,averages.snapshot().maf.litersPerHour!!,1e-9)
        averages.reset()
        assertNull(averages.snapshot().ecu.litersPerHour)
        assertNull(averages.snapshot().maf.litersPerHour)
    }

    @Test fun expiryRecalculatesEffectiveFlowWithoutInventingAnotherFuelSample() {
        val selector = NativeFuelRate.Selector()
        val direct = NativeFuelRate.direct(10.0,1000)!!
        val maf = NativeFuelRate.estimate(20.0,1200)!!
        val both = selector.select(direct,maf,1200)!!
        val onlyMaf = selector.select(direct,maf,3001)!!
        assertEquals(1200L,both.calculatedAt)
        assertEquals(1200L,onlyMaf.at)
        assertEquals(3001L,onlyMaf.calculatedAt)
        assertEquals(3001L,selector.select(direct,maf,3100)!!.calculatedAt)
        assertNull(selector.select(direct,maf,3201))
    }

    @Test fun effectiveRateUsesOnlyCurrentMethodsAndRealTimestamps() {
        val a = NativeFuelRate.direct(10.0,1000)!!
        val b = NativeFuelRate.estimate(20.0,1200)!!
        val blend = NativeFuelRate.combine(a,b,1200)!!
        assertEquals(NativeFuelRate.Source.BLEND,blend.source)
        assertEquals(1200L,blend.at)
        assertEquals((10.0+b.litersPerHour)/2,blend.litersPerHour,1e-9)
        assertEquals(b,NativeFuelRate.combine(a,b,3001))
        assertEquals(a,NativeFuelRate.combine(a,null,1200))
        assertNull(NativeFuelRate.combine(a,b,3201))
        assertEquals(0.0,NativeFuelRate.combine(NativeFuelRate.direct(0.0,1200),null,1200)!!.litersPerHour,0.0)
    }
}
