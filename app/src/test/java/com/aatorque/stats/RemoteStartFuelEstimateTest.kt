package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteStartFuelEstimateTest {
    @Test fun propulsionAtFirstContactExcludesObservedNormalLaunchDelay() {
        assertEquals(false, RemoteStartFuelEstimate.permitsStartup(4, 1798565501846L - 1798565476570L))
        assertEquals(false, RemoteStartFuelEstimate.permitsStartup(4, null))
        assertEquals(false, RemoteStartFuelEstimate.permitsStartup(4, 59999L))
        assertEquals(true, RemoteStartFuelEstimate.permitsStartup(4, 60000L))
        assertEquals(true, RemoteStartFuelEstimate.permitsStartup(4, 239206L))
        assertEquals(true, RemoteStartFuelEstimate.permitsStartup(0, 25276L))
        assertEquals(true, RemoteStartFuelEstimate.permitsStartup(null, 25276L))
    }

    @Test fun accRejectsProvisionalEstimate() {
        val e = RemoteStartFuelEstimate()
        e.disconnected(0)
        assertNull(e.observe(1000, 10, false, false, false, null, false))
        val r = e.observe(3000, 10, true, false, true, null, false)!!
        assertEquals("acc_rejected", r.reason)
        assertEquals(10L, r.connectionEpoch)
        assertEquals(0.0, r.gallons, 0.0)
    }
    @Test fun continuesUntilFuelRecoversEvenAfterRunningConfirmed() {
        val e = RemoteStartFuelEstimate()
        e.disconnected(0)
        e.observe(1000, 10, false, false, false, null, false)
        for (i in 1..4) e.observe(1000L + i * 60_000L, 10, false, i >= 3, false, null, false)
        val r = e.observe(301000, 10, false, true, false, 0.007, true)!!
        assertEquals(0.07, r.gallons, 1e-9)
        assertEquals(0.007, r.recoveredGallons!!, 0.0)
        assertNull(e.observe(303000, 10, false, true, false, null, false))
    }
    @Test fun fuelBeforeRunningConfirmationRetainsOriginalGap() {
        val e = RemoteStartFuelEstimate()
        e.disconnected(0)
        assertNull(e.observe(1000, 10, false, false, false, null, false))
        assertNull(e.observe(3150, 10, false, false, false, 0.00009, true))
        val r = e.observe(3561, 10, false, true, false, null, false)!!
        assertEquals(2150L, r.durationMs)
        assertEquals(10L, r.connectionEpoch)
        assertEquals(true, r.runningConfirmed)
        assertEquals(0.00009, r.recoveredGallons!!, 0.0)
    }
    @Test fun capIsFifteenMinutes() {
        val e = RemoteStartFuelEstimate()
        e.disconnected(0)
        e.observe(1000, 10, false, false, false, null, false)
        for (i in 1..14) e.observe(1000L + i * 60_000L, 10, false, false, false, null, false)
        val r = e.observe(901000, 10, false, false, false, null, false)!!
        assertEquals(0.21, r.gallons, 1e-9)
        assertEquals("duration_cap", r.reason)
    }
    @Test fun existingConnectionOnProcessStartIsNotEstimated() {
        val e = RemoteStartFuelEstimate()
        assertNull(e.observe(1000, 10, false, false, false, null, false))
        assertNull(e.observe(61000, 10, false, true, false, 0.01, true))
    }
    @Test fun disconnectWithoutRunningRemainsUnconfirmed() {
        val e = RemoteStartFuelEstimate()
        e.disconnected(0)
        e.observe(1000, 10, false, false, false, null, false)
        e.observe(61000, 10, false, false, false, null, false)
        val r = e.disconnected(63000)!!
        assertEquals(false, r.runningConfirmed)
        assertEquals(0.014, r.gallons, 1e-9)
    }
}
