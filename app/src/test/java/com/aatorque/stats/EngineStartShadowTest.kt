package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class EngineStartShadowTest {
    private val s = EngineStartShadow()
    private val t = 1798241231853L
    private fun runAt(epoch: Long = t + 768000, start: Long? = t, still: Boolean? = true) =
        s.observe(epoch + 12000, epoch, "RUNNING", false, 4, 750, still, start, false)!!

    @Test fun christmasAndReconnect() {
        s.power(true, t + 726000)
        val result = runAt()
        assertTrue(result.contains("origin=PROBABLE_REMOTE"))
        assertTrue(result.contains("legacyRuntimeConfirmed=false"))
        assertTrue(result.contains("powerLeadMs=726000"))
        assertTrue(runAt(t + 800000, t + 151, false).contains("reconnect=true"))
    }

    @Test fun movingCannotBecomeRemoteAtStop() {
        s.power(true, t + 726000)
        runAt(still = false)
        assertTrue(runAt().contains("origin=ALREADY_RUNNING"))
    }

    @Test fun disconnectedAndAccAreIndependent() {
        assertTrue(s.observe(t, 0, "DISCONNECTED", false, null, null, null, null)!!.contains("physical=DISCONNECTED"))
        assertTrue(s.observe(t, t, "OFF", true, 1, 0, true, null)!!.contains("electrical=ACC physical=STOPPED"))
        assertTrue(s.observe(t, t, "UNKNOWN", false, 3, null, true, null)!!.contains("POSSIBLE_START"))
    }

    @Test fun secondStartWithoutDisconnectAndStaleRuntime() {
        s.power(true, t + 726000)
        runAt()
        s.observe(t + 781000, t + 768000, "OFF", true, 0, 0, true, null)
        assertTrue(s.observe(t + 782000, t + 768000, "RUNNING", false, 4, 700, true, t)!!.contains("origin=UNDETERMINED"))
        assertTrue(s.observe(t + 800000, t + 768000, "RUNNING", false, 4, 700, true, t + 790000)!!.contains("origin=OBSERVED_START"))
    }

    @Test fun powerBounceDoesNotManufactureLateWake() {
        s.power(true, t + 59000)
        s.power(false, t + 60000)
        s.power(true, t + 61000)
        assertTrue(runAt().contains("powerLeadMs=59000"))
        assertTrue(runAt().contains("origin=UNDETERMINED"))
    }

    @Test fun noPowerOrRuntimeOrMotionProof() {
        assertTrue(runAt().contains("origin=UNDETERMINED"))
        assertTrue(runAt(start = null).contains("origin=UNDETERMINED"))
        assertTrue(runAt(still = null).contains("origin=UNDETERMINED"))
    }
}
