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
        read(frame(1000,14.0,1.0,100))
        assertNull(read(frame(1100,15.0,1.0)))
        assertNotNull(read(frame(2000,15.0,1.0)))
    }
}
