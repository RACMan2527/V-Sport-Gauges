package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class StartupReleaseStatusTest {
    @Test fun aNewProjectionRechecksAfterProcessStartupCompleted() {
        val state = StartupReleaseStatus()
        assertTrue(state.request())
        assertFalse(state.request())
        state.complete("3.28.19", false)
        assertFalse(state.pending)
        assertTrue(state.request())
        state.complete("3.28.23", true)
        assertTrue(state.updateAvailable)
    }

    @Test fun availableNoticePulsesForFifteenSecondsAfterDisplayThenStays() {
        val state = StartupReleaseStatus()
        state.request()
        state.complete("3.28.23", true)
        assertTrue(state.pulsing(60_000))
        assertTrue(state.displayed(60_000))
        assertFalse(state.displayed(65_000))
        assertTrue(state.pulsing(74_999))
        assertFalse(state.pulsing(75_000))
        assertTrue(state.visible())
    }

    @Test fun noUpdateNeverCreatesAnIndicator() {
        val state = StartupReleaseStatus()
        state.complete("3.28.23", false)
        assertFalse(state.visible())
        assertFalse(state.pulsing(60_000))
        assertFalse(state.displayed(60_000))
        state.manualResult("3.28.24", true)
        assertTrue(state.visible())
        state.manualResult("3.28.23", false)
        assertFalse(state.visible())
        assertFalse(state.pulsing(60_001))
    }

    @Test fun manualLookupCanExposeNewReleaseButIdenticalChecksDoNotRestartPulse() {
        val state = StartupReleaseStatus()
        state.complete("3.28.19", false)
        state.displayed(0)
        assertFalse(state.visible())
        state.manualResult("3.28.23", true)
        assertTrue(state.visible())
        state.displayed(20_000)
        state.manualResult("3.28.23", true)
        assertFalse(state.pulsing(35_000))
        assertTrue(state.visible())
    }

    @Test fun fiveMinuteRefreshOnlyWhileProjectedWithoutAnUpdate() {
        val state = StartupReleaseStatus()
        state.complete("3.29.5", false)
        assertNull(state.refreshDelayMs())
        assertFalse(state.requestRefresh())
        assertTrue(state.projectionStarted())
        assertFalse(state.projectionStarted())
        assertEquals(300_000L, state.refreshDelayMs())
        assertTrue(state.requestRefresh())
        assertFalse(state.requestRefresh())
        assertNull(state.refreshDelayMs())
        state.complete("3.29.6", true)
        assertTrue(state.visible())
        assertNull(state.refreshDelayMs())
        assertFalse(state.requestRefresh())
    }

    @Test fun disconnectCancelsOnlyTheMidSessionRefresh() {
        val state = StartupReleaseStatus()
        state.projectionStarted()
        state.request()
        assertFalse(state.projectionEnded())
        assertTrue(state.pending)
        state.complete("3.29.5", false)
        assertNull(state.refreshDelayMs())
        state.projectionStarted()
        assertTrue(state.requestRefresh())
        assertTrue(state.projectionEnded())
        assertFalse(state.pending)
        assertFalse(state.requestRefresh())
        assertTrue(state.projectionStarted())
        assertEquals(300_000L, state.refreshDelayMs())
    }

    @Test fun manualDiscoveryStopsRefreshAndRepeatedResultDoesNotRestartPulse() {
        val state = StartupReleaseStatus()
        state.projectionStarted()
        state.complete("3.29.5", false)
        assertTrue(state.requestRefresh())
        assertTrue(state.manualResult("3.29.6", true))
        assertFalse(state.cancelRefresh())
        assertFalse(state.pending)
        assertNull(state.refreshDelayMs())
        assertTrue(state.displayed(10_000L))
        state.complete("3.29.6", true)
        assertFalse(state.pulsing(25_000L))
        assertTrue(state.visible())
    }

    @Test fun failedOrSupersededRefreshWaitsAnotherIntervalWithoutClearingState() {
        val state = StartupReleaseStatus()
        state.projectionStarted()
        state.complete("3.29.5", false)
        assertTrue(state.requestRefresh())
        assertTrue(state.cancelRefresh())
        assertEquals("3.29.5", state.versionName)
        assertFalse(state.visible())
        assertEquals(300_000L, state.refreshDelayMs())
        assertTrue(state.requestRefresh())
        assertTrue(state.manualResult("3.29.5", false))
        assertFalse(state.cancelRefresh())
        assertEquals(300_000L, state.refreshDelayMs())
    }

    @Test fun successfulManualCheckAlsoSupersedesStartupLookup() {
        val state = StartupReleaseStatus()
        assertTrue(state.request())
        assertTrue(state.manualResult("3.29.6", true))
        assertFalse(state.pending)
        assertTrue(state.visible())
        assertFalse(state.manualResult("3.29.6", true))
    }
}
