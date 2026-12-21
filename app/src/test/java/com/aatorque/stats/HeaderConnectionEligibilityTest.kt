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
                val display = HeaderStatus.engineForDisplay(false, engine, stopped)
                assertEquals(disconnected, display)
                assertFalse(HeaderStatus.aplEligible(display))
                assertTrue(icons(display).isEmpty())
            }
        }
    }

    @Test fun dashboardConnectedCannotOverrideSharedEcuDisconnect() {
        for (stopped in listOf(false, true)) {
            val display = HeaderStatus.engineForDisplay(true, disconnected, stopped)
            assertEquals(disconnected, display)
            assertTrue(icons(display).isEmpty())
            assertEquals(HeaderStatus.Icon.NONE, HeaderStatus.select(false, display, true))
        }
    }

    @Test fun connectedOffOrAccHidesApl() {
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF), icons(HeaderStatus.engineForDisplay(true, off, true)))
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_OFF), icons(HeaderStatus.engineForDisplay(true, unknown, true)))
    }

    @Test fun connectedUnknownAndRunningRetainExistingEligibility() {
        assertEquals(listOf(HeaderStatus.Icon.ENGINE_UNKNOWN, HeaderStatus.Icon.APL),
            icons(HeaderStatus.engineForDisplay(true, unknown, false)))
        assertEquals(listOf(HeaderStatus.Icon.APL), icons(HeaderStatus.engineForDisplay(true, running, false)))
        assertTrue(icons(HeaderStatus.engineForDisplay(true, running, false), false).isEmpty())
    }

    @Test fun unrelatedHeaderIndicatorsRemainEligibleWhileDisconnected() {
        assertEquals(listOf(HeaderStatus.Icon.BROKEN_LINK, HeaderStatus.Icon.BATTERY,
            HeaderStatus.Icon.ROAD_DATABASE, HeaderStatus.Icon.UPDATE),
            HeaderStatus.visibleIcons(true, disconnected, true, true, true, true))
    }
}
