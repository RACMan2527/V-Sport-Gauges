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
}
