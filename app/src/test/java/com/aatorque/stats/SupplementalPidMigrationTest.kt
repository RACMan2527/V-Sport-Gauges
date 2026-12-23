package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class SupplementalPidMigrationTest {
    @Test fun manualIntervalDoesNotDependOnSourceTimestampAndRestrictedRemainsTwoSeconds() {
        for (period in listOf(50L, 100L, 125L, 500L)) {
            assertEquals(period, SupplementalPidPolicy.period(false, period))
            assertFalse(SupplementalPidPolicy.due(1000L + period - 1, 1000L, period, false))
            assertTrue(SupplementalPidPolicy.due(1000L + period, 1000L, period, false))
            assertFalse(SupplementalPidPolicy.due(1000L + period, 1000L, period, true))
            assertTrue(SupplementalPidPolicy.due(1000L, null, period, false))
        }
        assertEquals(2000L, SupplementalPidPolicy.period(true, 100L))
    }

    @Test fun optionalAplPidHasSameAcceptedCanonicalAndRecordingValue() {
        val manager = PidDataManager.process
        val wall = 1_800_000_000_000L
        val generation = PidSampleCache.beginSession(0L, wall)
        try {
            val session = manager.data.activeSession()!!
            val pid = AplPidInventory.requirements.first { it.key == "oil_pressure" }.id
            val quality = PidValidator.Quality.VALID
            val token = wall + 10L
            val accepted = PidSampleCache.publish(generation, pid, 40.0, token, quality, 20L, wall + 20L)!!
            assertEquals(accepted.value, manager.data.currentReading(session, pid)?.value)
            assertEquals(token, manager.data.currentReading(session, pid)?.sourceToken)
            assertSame(accepted, PidSampleCache.snapshot(generation)[pid])
            val repeat = PidSampleCache.publish(generation, pid, 40.0, token, quality, 120L, wall + 120L)!!
            assertEquals(PidValidator.Quality.STALE, repeat.quality)
            assertEquals(110L, repeat.ageMs(120L))
            assertEquals(PidDataStore.Outcome.VALID, manager.data.state(session, pid)?.outcome)
            PidSampleCache.publish(generation, pid, null, 0L, PidValidator.Quality.SUSPECT,
                220L, wall + 220L, "response_size")
            assertNull(manager.data.currentReading(session, pid))
            assertEquals(PidDataStore.Outcome.MISSING, manager.data.state(session, pid)?.outcome)
            assertNull(PidSampleCache.snapshot(generation)[pid]?.value)
        } finally { PidSampleCache.endSession(generation) }
    }

    @Test fun optionalDemandIsReleasedWithoutRemovingCoreOrGaugeRequirements() {
        val manager = PidDataManager()
        val core = manager.subscribe("core-readiness", CorePidInventory.ids)
        val oil = AplPidInventory.requirements.first { it.key == "oil_pressure" }.id
        val gauge = manager.subscribe("gauge:dashboard", listOf(oil))
        val apl = manager.subscribe("apl", AplPidInventory.ids)
        assertEquals(10, manager.demandSnapshot().activePidIds.size)
        assertEquals(2, manager.demandSnapshot().subscriberCount(oil))
        apl.replacePids(emptySet())
        assertEquals(CorePidInventory.ids + oil, manager.demandSnapshot().activePidIds.toSet())
        apl.close()
        gauge.close()
        core.close()
        assertTrue(manager.demandSnapshot().activePidIds.isEmpty())
    }
}
