package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NativeFuelComparisonTest {
    private fun ecu(at: Long, rate: Double) =
        NativeFuelRate.direct(rate,at,NativeFuelRate.Source.DIRECT_22005E)!!
    private fun maf(at: Long, rate: Double) =
        NativeFuelRate.Sample(rate,at,NativeFuelRate.Source.ESTIMATED_MAF_0110)

    @Test fun timeAlignedDeltaUsesCommonWindowNotLatestSampleDifference() {
        val comparison = NativeFuelComparison()
        var a = ecu(0,10.0)
        var b = maf(500,8.5)
        comparison.observe(a,b,500)
        assertEquals(9.25,comparison.snapshot(500)!!.average,1e-9)
        assertNull(comparison.snapshot(500)!!.delta)
        for (i in 1L..4L) {
            a = ecu(i*1000,10.0+i)
            comparison.observe(a,b,i*1000)
            b = maf(i*1000+500,8.5+i)
            comparison.observe(a,b,i*1000+500)
        }
        val result = comparison.snapshot(4500)!!
        assertEquals(13.25,result.average,1e-9)
        assertEquals(2.0,result.delta!!,1e-9)
        comparison.observe(a,b,5000)
        assertEquals(result,comparison.snapshot(5000))
        assertNull(comparison.snapshot(6001))
    }

    @Test fun missingOrExpiredInputClearsComparisonWithoutAffectingFuelBlend() {
        val averages = NativeFuelAverages()
        for (t in 0L..3L) averages.observe(ecu(t*1000,8.0),maf(t*1000,10.0),t*1000)
        assertEquals(9.0,averages.comparisonValue(VirtualPid.FUEL_FLOW_AVG,3000)!!,0.0)
        assertEquals(-2.0,averages.comparisonValue(VirtualPid.FUEL_FLOW_DELTA,3000)!!,0.0)
        val estimated = maf(4000,10.0)
        averages.observe(null,estimated,4000)
        assertNull(averages.comparisonValue(VirtualPid.FUEL_FLOW_AVG,4000))
        assertNull(averages.comparisonValue(VirtualPid.FUEL_FLOW_DELTA,4000))
        assertEquals(estimated,NativeFuelRate.combine(null,estimated,4000))
        averages.observe(ecu(4500,0.0),maf(4500,0.0),4500)
        assertEquals(0.0,averages.comparisonValue(VirtualPid.FUEL_FLOW_AVG,4500)!!,0.0)
        assertNull(averages.comparisonValue(VirtualPid.FUEL_FLOW_DELTA,4500))
        averages.breakCoverage()
        assertNull(averages.comparisonValue(VirtualPid.FUEL_FLOW_AVG,4500))
        assertNotNull(averages.snapshot().ecu.litersPerHour)
        averages.reset()
        assertNull(averages.snapshot().ecu.litersPerHour)
    }

    @Test fun longGapAndWrongSourcesCannotPopulateDelta() {
        val comparison = NativeFuelComparison()
        comparison.observe(ecu(0,12.0),maf(0,8.0),0)
        comparison.observe(ecu(1000,12.0),maf(1000,8.0),1000)
        comparison.observe(ecu(4000,12.0),maf(4000,8.0),4000)
        assertNull(comparison.snapshot(4000)!!.delta)
        comparison.observe(maf(5000,12.0),maf(5000,8.0),5000)
        assertNull(comparison.snapshot(5000))
    }

    @Test fun registryUsesExistingVSportIdentifiersAndNativeUnits() {
        for (id in listOf(VirtualPid.FUEL_FLOW_AVG,VirtualPid.FUEL_FLOW_DELTA)) {
            val definition = VirtualPid.find("vs_"+id)!!
            assertEquals("L/h",definition.unit)
            assertTrue(VirtualPid.isFuelComparison(id))
            assertFalse(VirtualPid.isRollingFuel(id))
        }
        assertEquals(-19,VirtualPid.find("vs_VS_FUEL_FLOW_DELTA")!!.minimum)
    }
}
