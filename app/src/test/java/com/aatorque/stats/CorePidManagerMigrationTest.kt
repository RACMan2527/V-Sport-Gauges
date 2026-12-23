package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class CorePidManagerMigrationTest {
    private val manager = PidDataManager.process
    private val wall = 1_800_000_000_000L

    @Test fun oneSessionOwnsCoreDemandAndBothReadViewsUseAcceptedObservation() {
        val generation = PidSampleCache.beginSession(100L, wall)
        try {
            val session = manager.data.activeSession()!!
            assertEquals(generation, session.generation)
            assertTrue(manager.demandSnapshot().activePidIds.containsAll(CorePidInventory.ids))
            val pid = CorePidInventory.RPM
            PidSampleCache.publish(generation, pid, 700.0, wall + 10, PidValidator.Quality.VALID, 120, wall + 20)
            val first = manager.data.currentReading(session, pid)!!
            assertEquals(700.0, first.value, 0.0)
            assertEquals(first.sourceToken, PidSampleCache.coreSnapshot(generation).latest.getValue(pid).sourceToken)
            PidSampleCache.publish(generation, pid, 700.0, wall + 10, PidValidator.Quality.VALID, 220, wall + 120)
            assertSame(first, manager.data.currentReading(session, pid))
            assertEquals(PidValidator.Quality.STALE, PidSampleCache.coreSnapshot(generation).latest.getValue(pid).quality)
            // Neither view accepts an older completed read or inconsistent same-token RPM.
            PidSampleCache.publish(generation, pid, 850.0, wall + 30, PidValidator.Quality.VALID, 130, wall + 30)
            assertSame(first, manager.data.currentReading(session, pid))
            PidSampleCache.publish(generation, pid, 800.0, wall + 10, PidValidator.Quality.VALID, 320, wall + 220)
            assertNull(manager.data.currentReading(session, pid))
            assertSame(first, manager.data.state(session, pid)?.lastUsable)
            val projected = PidSampleCache.coreSnapshot(generation)
            assertEquals(PidValidator.Quality.SUSPECT, projected.latest.getValue(pid).quality)
            assertEquals(first.value, projected.lastUsable.getValue(pid).value!!, 0.0)
        } finally {
            PidSampleCache.endSession(generation)
        }
        assertNull(manager.data.activeSession())
        assertFalse(manager.demandSnapshot().ownersByPid.values.flatten().contains("core-readiness"))
    }

    @Test fun retiredConnectionCannotPublishToNewCoreSession() {
        val old = PidSampleCache.beginSession(0, wall)
        PidSampleCache.endSession(old)
        val generation = PidSampleCache.beginSession(100, wall + 100)
        try {
            val session = manager.data.activeSession()!!
            PidSampleCache.publish(old, CorePidInventory.RPM, 2500.0, wall + 150,
                PidValidator.Quality.VALID, 200, wall + 200)
            assertNull(manager.data.currentReading(session, CorePidInventory.RPM))
            assertTrue(PidSampleCache.coreSnapshot(generation).latest.isEmpty())
        } finally { PidSampleCache.endSession(generation) }
    }

    @Test fun simultaneouslyDueRuntimeConsumersShareOneResultIncludingFailure() {
        val cycle = RuntimeReadCycle<String>()
        var requests = 0
        assertEquals("running", cycle.readOnce { requests++; "running" })
        assertEquals("running", cycle.readOnce { requests++; "duplicate" })
        assertEquals(1, requests)
        cycle.reset()
        assertNull(cycle.readOnce { requests++; null })
        assertNull(cycle.readOnce { requests++; "retry" })
        assertEquals(2, requests)
        cycle.reset()
        assertEquals("off", cycle.readOnce { requests++; "off" })
        assertEquals(3, requests)
    }
}
