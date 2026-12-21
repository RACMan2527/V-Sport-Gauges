package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class HeaderIndicatorAttentionTest {
    private val waiting = AplRecorder.State.WAITING
    private val buffering = AplRecorder.State.INITIALIZING
    private val ready = AplRecorder.State.ARMED
    private val recording = AplRecorder.State.RECORDING
    private val saved = AplRecorder.State.SAVED
    private val hidden = PollingPerformanceMonitor.Mode.HIDDEN
    private val blue = PollingPerformanceMonitor.Mode.BLUE
    private val yellow = PollingPerformanceMonitor.Mode.YELLOW
    private val red = PollingPerformanceMonitor.Mode.RED

    @Test fun readyTimerStartsOnlyWhenVisibleAndRearmsAfterBuffering() {
        val n = AplReadyNotice()
        assertTrue(n.visible(true, waiting, 0, false, 0))
        assertTrue(n.visible(true, buffering, 10, false, 60_000))
        n.displayed(60_000)
        assertTrue(n.visible(true, buffering, 10, false, 80_000))
        assertTrue(n.visible(true, ready, 90_000, false, 90_000))
        assertTrue(n.visible(true, ready, 90_000, false, 120_000))
        n.displayed(120_000)
        assertTrue(n.visible(true, ready, 90_000, false, 134_999))
        assertFalse(n.visible(true, ready, 90_000, false, 135_000))
        assertTrue(n.visible(true, buffering, 136_000, false, 136_000))
        assertTrue(n.visible(true, ready, 137_000, false, 137_000))
    }

    @Test fun newRecorderTransitionRearmsEvenIfIntermediateStateWasNotRendered() {
        val n = AplReadyNotice()
        n.visible(true, ready, 100, false, 100)
        n.displayed(100)
        assertFalse(n.visible(true, ready, 100, false, 15_100))
        assertTrue(n.visible(true, ready, 20_000, false, 20_001))
    }

    @Test fun recordingAndUnreadSaveNeverTimeOutAndOffSuppressesAll() {
        val n = AplReadyNotice()
        assertTrue(n.visible(true, recording, 0, false, 0))
        n.displayed(0)
        assertTrue(n.visible(true, recording, 0, false, 60_000))
        assertTrue(n.visible(true, saved, 60_001, true, 60_001))
        n.displayed(60_001)
        assertTrue(n.visible(true, saved, 60_001, true, 90_000))
        assertTrue(n.visible(true, saved, 60_001, false, 90_001))
        n.displayed(90_001)
        assertFalse(n.visible(true, saved, 60_001, false, 105_001))
        assertFalse(n.visible(false, recording, 106_000, false, 106_000))
        assertTrue(n.visible(true, ready, 110_000, false, 110_000))
    }

    @Test fun healthyRecoveryHasFifteenVisibleSecondsAndWarningsDoNotExpire() {
        val n = PidRecoveryNotice()
        assertEquals(hidden, n.displayMode(true, hidden, 0, true, 0))
        for (warning in listOf(blue, yellow, red)) {
            assertEquals(warning, n.displayMode(true, warning, 100, false, 100))
            n.displayed(100)
            assertEquals(warning, n.displayMode(true, warning, 100, false, 60_000))
        }
        assertEquals(blue, n.displayMode(true, hidden, 70_000, true, 70_000))
        assertEquals(blue, n.displayMode(true, hidden, 70_000, true, 100_000))
        n.displayed(100_000)
        assertEquals(blue, n.displayMode(true, hidden, 70_000, true, 114_999))
        assertEquals(hidden, n.displayMode(true, hidden, 70_000, true, 115_000))
        assertEquals(red, n.displayMode(true, red, 116_000, false, 116_000))
        assertEquals(blue, n.displayMode(true, hidden, 120_000, true, 120_000))
    }

    @Test fun learningOrStoppedNeverShowsFalseRecoveryAndIndicatorsAreIndependent() {
        val s = HeaderIndicatorAttention()
        assertEquals(hidden, s.delivery.displayMode(true, hidden, 123, false, 125))
        assertEquals(hidden, s.delivery.displayMode(false, red, 120, false, 125))
        assertEquals(blue, s.delivery.displayMode(true, hidden, 200, true, 200))
        s.delivery.displayed(200)
        assertEquals(hidden, s.delivery.displayMode(true, hidden, 200, true, 15_200))
        assertEquals(yellow, s.polling.displayMode(true, yellow, 200, false, 15_200))
        assertEquals(blue, s.polling.displayMode(true, hidden, 16_000, true, 16_000))
    }
}
