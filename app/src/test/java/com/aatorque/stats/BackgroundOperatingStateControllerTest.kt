package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundOperatingStateControllerTest {
    private val disconnected = BackgroundOperatingStateController.State.DISCONNECTED
    private val restricted = BackgroundOperatingStateController.State.RESTRICTED
    private val full = BackgroundOperatingStateController.State.FULL
    private val running = EngineState.State.RUNNING
    private val unknown = EngineState.State.UNKNOWN
    private val off = EngineState.State.OFF

    @Test fun connectionAndRpmAloneAreNotEnough() {
        val c = BackgroundOperatingStateController()
        assertEquals(disconnected, c.update(false, running, true))
        assertEquals(restricted, c.update(true, unknown, true))
        assertEquals(restricted, c.update(true, running, false))
        assertEquals(full, c.update(true, running, true))
    }

    @Test fun accCannotEnableFullOperation() {
        val c = BackgroundOperatingStateController()
        assertEquals(restricted, c.update(true, off, true))
    }

    @Test fun transientLossDoesNotStopEstablishedOperation() {
        val c = BackgroundOperatingStateController()
        c.update(true, running, true)
        assertEquals(full, c.update(true, running, false))
        assertEquals(full, c.update(true, unknown, false))
    }

    @Test fun confirmedOffAndDisconnectRequireNewReadiness() {
        val c = BackgroundOperatingStateController()
        c.update(true, running, true)
        assertEquals(restricted, c.update(true, off, true))
        assertEquals(restricted, c.update(true, running, false))
        assertEquals(full, c.update(true, running, true))
        assertEquals(disconnected, c.update(false, running, true))
        assertEquals(restricted, c.update(true, running, false))
    }

    @Test fun sourceTimestampMustBeCurrentAndWithinSession() {
        val start = 1797000000000L
        val wall = start + 10000L
        assertTrue(BackgroundCoreReadiness.current(wall - 1000L, start, wall))
        assertFalse(BackgroundCoreReadiness.current(wall - 2001L, start, wall))
        assertFalse(BackgroundCoreReadiness.current(start - 1L, start, start))
        assertFalse(BackgroundCoreReadiness.current(wall + 1L, start, wall))
        assertFalse(BackgroundCoreReadiness.current(0L, start, wall))
    }
}
