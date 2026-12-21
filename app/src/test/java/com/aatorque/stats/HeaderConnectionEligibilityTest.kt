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
}
