package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RemoteIgnitionPolicyTest {
    @Test fun missedStartAndMovingCounterexamples() {
        val motion = RemoteStartStartupMotion()
        assertFalse(motion.permits(154863L,true))
        motion.observe(false,RemoteStartStartupMotion.meaningfulDistance(0.00028997),true)
        assertTrue(motion.permits(154863L,true))
        assertFalse(motion.permits(59999L,true))
        assertFalse(motion.permits(154863L,false))
        assertFalse(motion.permits(900001L,true))
        val result = RemoteStartFuelEstimate.fromRuntime(1798290155693L,1798290310556L,
            1798290566168L,0L,false,true,true,motion.permits(154863L,true),null)
        assertEquals(410475L,result!!.durationMs)
        motion.reset()
        motion.observe(false,true,false)
        motion.observe(true,false,true)
        assertFalse(motion.permits(154863L,true))
        motion.reset()
        motion.observe(true,false,true)
        motion.observe(false,true,false)
        assertTrue(motion.permits(0L,true))
    }

    @Test fun resumeRequiresSameRecentUnpaidEngineStart() {
        fun valid(start: Long, now: Long, paid: Long) =
            RemoteStartStartupMotion.resume(100000L,start,300000L,now,paid)
        assertTrue(valid(100100L,320000L,0L))
        assertFalse(valid(106000L,320000L,0L))
        assertFalse(valid(100100L,420001L,0L))
        assertFalse(valid(100100L,320000L,100000L))
    }

    @Test fun retiredImportsAreNotRestoredAsLearnedRecoveryTargets() {
        val store = PidDataStore()
        val keep = setOf("221c1b,-318725782", "22199a,65")
        store.restoreLearnedCustom(keep + setOf("22207e,1", "2220D0,-123", "22207E,0"))
        assertEquals(keep, store.learnedCustom())
    }
}
