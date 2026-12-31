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

    @Test fun transientLiveIncidentsRemainVisibleUntilTheSessionResets() {
        val history=SessionDeliveryHistory()
        fun observe(status:PidHealthEvidence.Status, time:Long, running:Boolean=true) {
            val row=PidHealthMonitor.Row("0c,0",status,null,null,null,null,null,listOf("core"),true,0L)
            history.observe(time,PidHealthMonitor.Snapshot(rows=listOf(row),running=running))
        }
        observe(PidHealthEvidence.Status.INVALID,1000L)
        observe(PidHealthEvidence.Status.INVALID,2000L)
        observe(PidHealthEvidence.Status.RESPONDING,3000L)
        observe(PidHealthEvidence.Status.MISSING,4000L)
        observe(PidHealthEvidence.Status.UNRESPONSIVE,5000L)
        observe(PidHealthEvidence.Status.SOURCE_STOPPED,6000L)
        history.observe(7000L,PidHealthMonitor.Snapshot())
        observe(PidHealthEvidence.Status.MISSING,8000L)
        observe(PidHealthEvidence.Status.RESPONDING,9000L)
        observe(PidHealthEvidence.Status.MISSING,10000L)
        observe(PidHealthEvidence.Status.RESPONDING,11000L)
        observe(PidHealthEvidence.Status.INVALID,12000L,false)
        val saved=history.snapshot()
        assertEquals(1L,saved.invalidIncidents)
        assertEquals(2L,saved.missingIncidents)
        assertEquals(0L,saved.faults) // no two-second sustained fault
        assertEquals(0L,saved.missing) // distinct from failed adapter replies
        history.reset("explicit_reset")
        assertEquals(SessionDeliveryHistory.Snapshot(),history.snapshot())
    }
}
