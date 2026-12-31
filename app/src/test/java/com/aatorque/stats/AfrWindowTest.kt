package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AfrWindowTest {
    private val window = AfrWindow()
    private val logs = mutableListOf<String>()
    private fun frame(t: Long, a: Double, b: Double, delay: Long = 0L) =
        ObdFrame(900.0,20.0,extra=mapOf("0110" to a,"22009D" to b),
            sampledAt=mapOf("0110" to t,"22009D" to t+delay))
    private fun read(f: ObdFrame, epoch: Long = 1L, now: Long = f.sampledAt.values.maxOrNull()!!) =
        window.observe(f,now,epoch) { logs.add(it) }?.value

    @Test fun rejectsLoggedExtremesBeforeGaugeUpdate() {
        assertNull(read(frame(1000,2.52,0.02,59)))
        assertNull(read(frame(2000,1.65,3.36,72)))
        assertNull(read(frame(3000,11.75,0.02)))
        assertNull(read(frame(4000,14.7,0.0)))
        assertNull(read(frame(5000,Double.NaN,1.0)))
        assertNull(read(frame(6000,14.7,1.0,201)))
        assertEquals(14.7,requireNotNull(read(frame(7000,14.7,1.0,55))),1e-9)
        assertTrue(logs.last().contains("deltaMs=55"))
        assertTrue(AfrWindow.eligible(8.0) && AfrWindow.eligible(22.0))
        assertFalse(AfrWindow.eligible(2.153846) || AfrWindow.eligible(587.5))
    }

    @Test fun comparesIntegratedMassNotMeanOfRatios() {
        read(frame(0,10.0,1.0))
        read(frame(1000,10.0,1.0))
        read(frame(2000,40.0,2.0))
        assertNull(window.comparison)
        val last = frame(3000,40.0,2.0)
        assertEquals(20.0,requireNotNull(read(last)),1e-9)
        assertEquals(75.0/4.5,requireNotNull(window.comparison),1e-9)
        read(last.copy())
        assertEquals(4,logs.size)
        assertNull(read(last,now=5001L))
        assertNull(window.comparison)
    }

    @Test fun alignsOffsetRampsAndResetsAtFuelCutGapAndReconnect() {
        // Both rates increase linearly, with fuel observed 100 ms later.
        fun ramp(t: Long) = frame(t,14.7*(1+t/1000.0),1+(t+100)/1000.0,100)
        for (t in listOf(0L,800L,1750L,3000L)) read(ramp(t))
        assertNull(window.comparison)
        read(ramp(3700))
        assertEquals(14.7,requireNotNull(window.comparison),1e-8)
        read(frame(4000,15.0,0.0))
        assertNull(window.comparison)
        for (t in 5L..9L) read(ramp(t*1000))
        assertNotNull(window.comparison)
        read(ramp(12000))
        assertNull(window.comparison)
        for (t in 13L..16L) read(ramp(t*1000))
        assertNotNull(window.comparison)
        read(ramp(17000),epoch=2L)
        assertNull(window.comparison)
    }

    @Test fun noReusingOneLegOfAPair() {
        val original=window.observe(frame(1000,14.0,1.0,100),1100,1) { logs.add(it) }
        // A single leg advancing must not publish a new AFR. The previously
        // validated result keeps both its value and its physical timestamp.
        val held=window.observe(frame(1100,15.0,1.0),1100,1) { logs.add(it) }
        assertEquals(original,held)
        assertEquals(1,logs.size)
        assertEquals(15.0,requireNotNull(read(frame(2000,15.0,1.0))),1e-9)
    }

    @Test fun normalRotatingFramesHoldOnlyTheOriginalValidPairUntilExpiry() {
        val initial=frame(1000,14.7,1.0,50)
        val pair=requireNotNull(window.observe(initial,1050,1) { logs.add(it) })
        // MAF has advanced, but mass flow is still the prior reading.
        val mismatched=frame(1800,15.1,1.0,-750)
        assertEquals(pair,window.observe(mismatched,1850,1) { logs.add(it) })
        assertEquals(pair,window.observe(mismatched,3000,1) { logs.add(it) })
        assertNull(window.observe(mismatched,3001,1) { logs.add(it) })
        assertEquals(1000L,pair.at)
        val next=requireNotNull(window.observe(frame(3100,15.2,1.0,50),3150,1) { logs.add(it) })
        assertEquals(3100L,next.at)
        assertEquals(15.2,next.value,1e-9)
    }

    @Test fun rejectTransientOutlierWithoutReseedingAndClearOnFuelCutOrSourceChange() {
        val good=requireNotNull(window.observe(frame(1000,14.7,1.0),1000,1) { logs.add(it) })
        assertEquals(good,window.observe(frame(1100,43.0,1.0),1100,1) { logs.add(it) })
        assertTrue(logs.last().contains("usable=false held=true"))
        assertNull(window.observe(frame(1200,14.7,0.0),1200,1) { logs.add(it) })
        assertNull(window.comparison)
        assertNotNull(read(frame(1300,14.7,1.0)))
        assertNull(read(frame(1400,14.7,1.0).copy(rpm=0.0)))
        assertNotNull(read(frame(1500,14.7,1.0)))
        assertNull(read(frame(1600,14.7,1.0,-300),epoch=2L))
        assertNull(window.observe(null,1700,2) { logs.add(it) })
    }

    @Test fun independentTokensPreserveSharedMassWindowDuringNormalTimestampSkew() {
        // Rates are constant and the two independent sources alternate.
        val pairs=listOf(0L to 0L,800L to 0L,800L to 850L,1600L to 850L,
            1600L to 1650L,2400L to 1650L,2400L to 2450L,3200L to 2450L,
            3200L to 3250L)
        for ((a,b) in pairs) read(frame(a,14.7,1.0,b-a))
        assertEquals(14.7,requireNotNull(window.comparison),1e-8)
        assertTrue(logs.any { "reason=timestamp_skew" in it && "held=true" in it })
    }
}
