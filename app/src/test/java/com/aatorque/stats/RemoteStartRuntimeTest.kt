package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RemoteStartRuntimeTest {
    private val epoch = 1_797_000_000_000L
    @Test fun confirmsDelayedRpmAndEstimatesGap() {
        val r = RemoteStartFuelEstimate.fromRuntime(epoch, epoch, epoch+60_000, epoch+59_000,
            true, true, false, true, 0.001)
        assertNotNull(r)
        assertEquals(60_000L, r!!.durationMs)
        assertEquals(0.014, r.gallons, 0.000001)
    }
    @Test fun rejectsOrdinaryStartMotionAndInvalidWindows() {
        fun result(start: Long, fuel: Long, rpm: Long, stationary: Boolean) =
            RemoteStartFuelEstimate.fromRuntime(start, epoch, fuel, rpm, true, true, false, stationary, null)
        assertNull(result(epoch, epoch+3_000, epoch+2_000, true))
        assertNull(result(epoch, epoch+60_000, epoch+59_000, false))
        assertNull(result(epoch-901_000, epoch+1_000, epoch+1_000, true))
        assertNull(result(epoch+20_000, epoch+60_000, epoch+59_000, true))
    }
    @Test fun increasingRuntimeCanConfirmWhileRpmUnknown() {
        assertNotNull(RemoteStartFuelEstimate.fromRuntime(epoch, epoch, epoch+60_000, 0,
            true, false, true, true, null))
        assertNull(RemoteStartFuelEstimate.fromRuntime(epoch, epoch, epoch+60_000, 0,
            true, false, false, true, null))
    }
}
