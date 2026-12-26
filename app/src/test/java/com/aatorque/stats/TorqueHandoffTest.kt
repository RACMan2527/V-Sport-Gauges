package com.aatorque.stats

import com.aatorque.stats.TorqueHandoff.Action.*
import org.junit.Assert.assertEquals
import org.junit.Test

class TorqueHandoffTest {
    @Test fun confirmedReleaseStartsExactlyOnce() {
        val gate = TorqueHandoff(100L,true)
        assertEquals(WAIT,gate.poll(500L,false,false))
        assertEquals(WAIT,gate.poll(5000L,true,false))
        assertEquals(WAIT,gate.poll(5749L,true,false))
        assertEquals(OPEN,gate.poll(5750L,true,false))
        assertEquals(DONE,gate.poll(6000L,true,false))
    }
    @Test fun noBlindOpenAfterTimeout() {
        val gate = TorqueHandoff(0L,true)
        assertEquals(WAIT,gate.poll(12000L,false,false))
        assertEquals(ABORT,gate.poll(12250L,false,false))
        assertEquals(DONE,gate.poll(13000L,true,false))
    }
    @Test fun cancellationWinsDuringSettle() {
        val gate = TorqueHandoff(0L,true)
        assertEquals(WAIT,gate.poll(500L,true,false))
        assertEquals(ABORT,gate.poll(1300L,true,true))
        assertEquals(DONE,gate.poll(1500L,true,false))
    }
    @Test fun unboundWaitsForGracePeriod() {
        val gate = TorqueHandoff(0L,false)
        assertEquals(WAIT,gate.poll(2999L,false,false))
        assertEquals(OPEN,gate.poll(3000L,false,false))
    }
}
