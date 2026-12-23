package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PidDataManagerTest {
    private val manager = PidDataManager()
    private val rpm = "0c,0"
    private val oil = "221c1b,-318725782"
    private val speed = "0d,0"

    @Test fun overlappingConsumersProduceOneDemandPerExactPid() {
        val gauge = manager.subscribe("gauge", listOf(rpm, rpm, oil))
        val apl = manager.subscribe("apl", listOf(rpm, speed))
        val snapshot = manager.demandSnapshot()
        assertEquals(listOf(rpm, oil, speed), snapshot.activePidIds)
        assertEquals(listOf("gauge", "apl"), snapshot.ownersByPid[rpm])
        assertEquals(2, snapshot.subscriberCount(rpm))
        assertEquals(1, snapshot.subscriberCount(oil))
        gauge.close()
        assertEquals(setOf(rpm, speed), manager.demandSnapshot().activePidIds.toSet())
        apl.close()
        assertTrue(manager.demandSnapshot().activePidIds.isEmpty())
    }

    @Test fun changingDashboardReplacesOnlyItsOwnDemand() {
        val gauge = manager.subscribe("dashboard", listOf(rpm, oil))
        val apl = manager.subscribe("apl", listOf(rpm))
        val original = manager.demandSnapshot()
        assertTrue(gauge.replacePids(listOf(speed)))
        val updated = manager.demandSnapshot()
        assertEquals(setOf(speed, rpm), updated.activePidIds.toSet())
        assertEquals(0, updated.subscriberCount(oil))
        assertEquals(1, updated.subscriberCount(rpm))
        assertEquals(original.revision + 1, updated.revision)
        assertEquals(setOf(rpm, oil), original.activePidIds.toSet())
        apl.close()
        assertEquals(listOf(speed), manager.demandSnapshot().activePidIds)
    }

    @Test fun sameOwnerNameDoesNotIdentifyTheSameConsumerInstance() {
        val first = manager.subscribe("dashboard", listOf(rpm))
        val second = manager.subscribe("dashboard", listOf(rpm))
        assertEquals(2, manager.demandSnapshot().subscriberCount(rpm))
        first.close()
        first.close()
        assertFalse(first.replacePids(listOf(speed)))
        assertEquals(1, manager.demandSnapshot().subscriberCount(rpm))
        assertEquals(0, manager.demandSnapshot().subscriberCount(speed))
        second.close()
        assertTrue(manager.demandSnapshot().activePidIds.isEmpty())
    }

    @Test fun repeatedReadsAndNoOpMutationsDoNotRebuildDemand() {
        val initial = manager.demandSnapshot()
        val idle = manager.subscribe("minimum")
        assertSame(initial, manager.demandSnapshot())
        idle.close()
        assertSame(initial, manager.demandSnapshot())
        val gauge = manager.subscribe("gauge", listOf(rpm, oil))
        val prior = manager.demandSnapshot()
        assertTrue(gauge.replacePids(listOf(oil, rpm, rpm)))
        repeat(1000) { assertSame(prior, manager.demandSnapshot()) }
        gauge.close()
        val ended = manager.demandSnapshot()
        gauge.close()
        assertSame(ended, manager.demandSnapshot())
    }

    @Test fun mutableInputAndPublishedSnapshotsCannotChangeManagerState() {
        val input = mutableListOf(oil, "221c1b,0")
        val handle = manager.subscribe("gauge", input)
        val snapshot = manager.demandSnapshot()
        input.clear()
        assertEquals(listOf(oil, "221c1b,0"), snapshot.activePidIds)
        assertEquals(1, snapshot.subscriberCount(oil))
        try {
            (snapshot.activePidIds as MutableList<String>).clear()
            fail("Published demand list was mutable")
        } catch (_: UnsupportedOperationException) { }
        try {
            (snapshot.ownersByPid as MutableMap<String, List<String>>).clear()
            fail("Published owners map was mutable")
        } catch (_: UnsupportedOperationException) { }
        try {
            (snapshot.ownersByPid.getValue(oil) as MutableList<String>).clear()
            fail("Published owner list was mutable")
        } catch (_: UnsupportedOperationException) { }
        handle.close()
        assertEquals(listOf(oil, "221c1b,0"), snapshot.activePidIds)
        assertTrue(manager.demandSnapshot().activePidIds.isEmpty())
    }

    @Test fun invalidReplacementLeavesExistingDemandUnchanged() {
        val gauge = manager.subscribe("gauge", listOf(rpm))
        val prior = manager.demandSnapshot()
        try {
            gauge.replacePids(listOf(speed, ""))
            fail("Blank identifier was accepted")
        } catch (_: IllegalArgumentException) { }
        assertSame(prior, manager.demandSnapshot())
    }

    @Test fun sharedEscaladeInputsRemainRegisteredUntilLastConsumerReleasesThem() {
        val hp = "e15b07,-2138499810"
        val dashboard = manager.subscribe("dashboard", listOf(hp, oil))
        val background = manager.subscribe("background", listOf(hp, oil))
        val apl = manager.subscribe("apl", listOf(rpm, hp, oil))
        val engine = manager.subscribe("engine", listOf(rpm))
        val minimum = manager.subscribe("minimum-validation", listOf(rpm, oil))
        val core = manager.subscribe("core", listOf(rpm))

        val running = manager.demandSnapshot()
        assertEquals(setOf(rpm, hp, oil), running.activePidIds.toSet())
        assertEquals(3, running.activePidIds.size)
        assertEquals(4, running.subscriberCount(rpm))
        assertEquals(3, running.subscriberCount(hp))
        assertEquals(4, running.subscriberCount(oil))

        dashboard.close()
        background.close()
        assertEquals(setOf(rpm, hp, oil), manager.demandSnapshot().activePidIds.toSet())
        assertEquals(1, manager.demandSnapshot().subscriberCount(hp))

        apl.close()
        assertEquals(setOf(rpm, oil), manager.demandSnapshot().activePidIds.toSet())
        minimum.close()
        assertEquals(listOf(rpm), manager.demandSnapshot().activePidIds)
        engine.close()
        assertEquals(listOf(rpm), manager.demandSnapshot().activePidIds)
        core.close()
        assertTrue(manager.demandSnapshot().activePidIds.isEmpty())

        // Previously published demand remains independent of lifecycle changes.
        assertEquals(3, running.activePidIds.size)
        assertEquals(4, running.subscriberCount(rpm))
    }

}
