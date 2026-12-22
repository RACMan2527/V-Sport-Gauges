package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class HeaderConnectionEligibilityTest {
    private val disconnected = EngineState.State.DISCONNECTED
    private val off = EngineState.State.OFF
    private val unknown = EngineState.State.UNKNOWN
    private val running = EngineState.State.RUNNING

    private fun icons(engine: EngineState.State, apl: Boolean = true) =
        HeaderStatus.visibleIcons(false, engine, apl, false, false, false)

    @Test fun startupHidesEngineAndAplRegardlessOfRetainedEngineState() {
        for (engine in EngineState.State.values()) {
            for (stopped in listOf(false, true)) {
                val display = HeaderStatus.engineForDisplay(false, engine, stopped, 60_000L)
                assertEquals(disconnected, display)
                assertFalse(HeaderStatus.aplEligible(display))
                assertTrue(icons(display).isEmpty())
            }
        }
    }

    @Test fun dashboardConnectedCannotOverrideSharedEcuDisconnect() {
        for (stopped in listOf(false, true)) {
            val display = HeaderStatus.engineForDisplay(true, disconnected, stopped, null)
            assertEquals(disconnected, display)
            assertTrue(icons(display).isEmpty())
            assertEquals(HeaderStatus.Icon.NONE, HeaderStatus.select(false, display, true))
        }
    }

    @Test fun connectedOffOrAccHidesApl() {
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF), icons(HeaderStatus.engineForDisplay(true, off, true, 10_000L)))
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF), icons(HeaderStatus.engineForDisplay(true, unknown, true, 10_000L)))
    }

    @Test fun connectedUnknownShowsOnlyEngineAndRunningShowsApl() {
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_UNKNOWN),
            icons(HeaderStatus.engineForDisplay(true, unknown, false, 10_000L)))
        assertEquals(listOf(HeaderStatus.Icon.APL), icons(HeaderStatus.engineForDisplay(true, running, false, 0L)))
        assertTrue(icons(HeaderStatus.engineForDisplay(true, running, false, 0L), false).isEmpty())
    }

    @Test fun graceHidesOffAndUnknownIncludingAccUntilTenSeconds() {
        for (age in listOf(0L, 3_008L, 5_070L, 9_999L)) {
            for (engine in listOf(off, unknown)) {
                for (stopped in listOf(false, true)) {
                    assertTrue(icons(HeaderStatus.engineForDisplay(true, engine, stopped, age)).isEmpty())
                }
            }
        }
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_UNKNOWN),
            icons(HeaderStatus.engineForDisplay(true, unknown, false, 10_000L)))
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF),
            icons(HeaderStatus.engineForDisplay(true, off, true, 10_000L)))
    }

    @Test fun runningCanEnableAplBeforeGraceWithoutEngineFlash() {
        assertTrue(icons(HeaderStatus.engineForDisplay(true, unknown, false, 0L)).isEmpty())
        assertEquals(listOf(HeaderStatus.Icon.APL),
            icons(HeaderStatus.engineForDisplay(true, running, false, 5_070L)))
        assertEquals(listOf(HeaderStatus.Icon.APL),
            icons(HeaderStatus.engineForDisplay(true, running, false, 10_000L)))
    }

    @Test fun freshConnectionAgeReappliesGraceButDashboardRecreationDoesNot() {
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF),
            icons(HeaderStatus.engineForDisplay(true, off, true, 60_000L)))
        assertTrue(icons(HeaderStatus.engineForDisplay(false, off, true, 60_000L)).isEmpty())
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF),
            icons(HeaderStatus.engineForDisplay(true, off, true, 60_001L)))
        assertTrue(icons(HeaderStatus.engineForDisplay(true, off, true, 0L)).isEmpty())
        assertTrue(icons(HeaderStatus.engineForDisplay(true, running, false, null)).isEmpty())
    }

    @Test fun unrelatedHeaderIndicatorsRemainEligibleWhileDisconnected() {
        assertEquals(listOf(HeaderStatus.Icon.BROKEN_LINK, HeaderStatus.Icon.BATTERY,
            HeaderStatus.Icon.ROAD_DATABASE, HeaderStatus.Icon.UPDATE),
            HeaderStatus.visibleIcons(true, disconnected, true, true, true, true))
    }

    @Test fun initialDashboardConnectedBeforeSharedEcuIsNotALostLink() {
        val session = HeaderConnectionSession()
        assertFalse(session.evaluate(0L, true, disconnected, false, null, false, false).rawFault)
        assertFalse(session.evaluate(27L, true, disconnected, false, null, false, false).rawFault)
        assertFalse(session.evaluate(28L, true, unknown, false, 0L, false, true).rawFault)
        val ready = session.evaluate(3_200L, true, running, false, 3_172L, false, true)
        assertFalse(ready.rawFault)
        assertEquals(running, ready.engine)
    }

    @Test fun backgroundConnectionAgeCannotConsumeDashboardGrace() {
        val session = HeaderConnectionSession()
        assertEquals(disconnected, session.evaluate(20_000L, true, unknown, false, 20_000L, false, true).engine)
        assertEquals(disconnected, session.evaluate(23_000L, true, off, true, 23_000L, false, true).engine)
        assertEquals(running, session.evaluate(24_000L, true, running, false, 24_000L, false, false).engine)
        assertFalse(session.evaluate(29_999L, true, running, false, 29_999L, false, true).rawFault)
        assertTrue(session.evaluate(30_000L, true, running, false, 30_000L, false, true).rawFault)
    }

    @Test fun genuineDisconnectedOrTorqueTimeoutStillWarns() {
        val session = HeaderConnectionSession()
        assertTrue(session.evaluate(5_000L, false, disconnected, false, null, true, false).rawFault)
        assertFalse(session.evaluate(6_000L, true, disconnected, false, null, false, false).rawFault)
        assertTrue(session.evaluate(16_000L, true, disconnected, false, null, false, false).rawFault)
        assertFalse(session.evaluate(17_000L, true, running, false, 1_000L, false, false).rawFault)
        assertTrue(session.evaluate(18_000L, true, disconnected, false, null, false, false).rawFault)
    }

    @Test fun unknownRequiresContinuousEvidenceAndRunningClearsItImmediately() {
        val session = HeaderConnectionSession()
        session.evaluate(0L, true, running, false, 50_000L, false, false)
        assertEquals(disconnected, session.evaluate(20_000L, true, unknown, false, 70_000L, false, false).engine)
        assertEquals(running, session.evaluate(29_999L, true, running, false, 79_999L, false, false).engine)
        assertEquals(disconnected, session.evaluate(30_000L, true, unknown, false, 80_000L, false, false).engine)
        assertEquals(unknown, session.evaluate(40_000L, true, unknown, false, 90_000L, false, false).engine)
        assertEquals(running, session.evaluate(40_001L, true, running, false, 90_001L, false, false).engine)
        assertEquals(off, session.evaluate(41_000L, true, off, true, 91_000L, false, false).engine)
    }

    @Test fun newDashboardResetsEligibilityButRunningAndOtherIconsRemainAvailable() {
        val session = HeaderConnectionSession()
        session.evaluate(0L, true, running, false, 100L, false, false)
        session.reset()
        val result = session.evaluate(60_000L, true, off, true, 60_100L, false, true)
        assertEquals(disconnected, result.engine)
        assertFalse(result.rawFault)
        assertEquals(off, session.evaluate(70_000L, true, off, true, 70_100L, false, false).engine)
    }
}
