package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class SessionDeliveryHistoryTest {
    @Test fun sessionTotalsCountAttemptsAndDeduplicateCachedRejections() {
        val history = SessionDeliveryHistory()
        history.acquisition(1,3)
        repeat(8) {
            history.rejectedSample("rpm",100L)
            history.rejectedSample("speed",0L)
        }
        history.rejectedSample("rpm",120L)
        history.observe(9000L,PidHealthMonitor.Snapshot())
        assertEquals(3L,history.snapshot().invalid)
        assertEquals(3L,history.snapshot().missing)
        assertEquals(0L,history.snapshot().faults)
        history.reset("confirmed_new_engine_session")
        assertEquals(SessionDeliveryHistory.Snapshot(),history.snapshot())
    }

    @Test fun recoveryAndDisconnectedSnapshotsNeverEraseSessionFaults() {
        val events = mutableListOf<String>()
        val history = SessionDeliveryHistory { events.add(it) }
        fun row(status: PidHealthEvidence.Status, duration: Long) =
            PidHealthMonitor.Row("0c,0",status,null,null,null,null,"test",listOf("core"),true,duration)
        history.observe(5000,PidHealthMonitor.Snapshot(
            rows=listOf(row(PidHealthEvidence.Status.MISSING,2000)),running=true))
        assertEquals(1L,history.snapshot().faults)
        history.recoveryAttempt("native","transport")
        history.observe(6000,PidHealthMonitor.Snapshot())
        assertEquals(1,history.snapshot().open)
        assertEquals(1L,history.snapshot().recoveryAttempts)
        history.observe(10000,PidHealthMonitor.Snapshot(
            rows=listOf(row(PidHealthEvidence.Status.RESPONDING,0)),running=true))
        assertEquals(1L,history.snapshot().faults)
        assertEquals(1L,history.snapshot().recovered)
        assertEquals(0,history.snapshot().open)
        assertTrue(events.any { it.contains("durationMs=7000") })
        history.reset("confirmed_new_engine_session")
        assertEquals(SessionDeliveryHistory.Snapshot(),history.snapshot())
    }
}
