package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AutoLaunchDisplaySessionTest {
    @Test fun disconnectBeforePausePreservesGauges() {
        val s = AutoLaunchDisplaySession()
        val token = Any()
        assertFalse(s.start())
        assertEquals(true, s.resume(token))
        assertEquals(true, s.end())
        assertFalse(s.pause(token))
    }

    @Test fun shutdownPauseBeforeDisconnectPreservesGauges() {
        val s = AutoLaunchDisplaySession()
        val token = Any()
        s.start()
        s.resume(token)
        assertTrue(s.pause(token))
        assertEquals(true, s.end())
        assertNull(s.confirmBackground(token))
    }

    @Test fun confirmedSwitchAwayRemainsBackground() {
        val s = AutoLaunchDisplaySession()
        val token = Any()
        s.start()
        s.resume(token)
        assertTrue(s.pause(token))
        assertEquals(false, s.confirmBackground(token))
        assertEquals(false, s.end())
    }

    @Test fun switchBackMakesGaugesLastAgain() {
        val s = AutoLaunchDisplaySession()
        val token = Any()
        s.start()
        s.resume(token)
        s.pause(token)
        s.confirmBackground(token)
        assertEquals(true, s.resume(token))
        assertEquals(true, s.end())
    }

    @Test fun shortPauseAndActivityReplacementDoNotClearDisplay() {
        val s = AutoLaunchDisplaySession()
        val old = Any()
        val replacement = Any()
        s.start()
        s.resume(old)
        s.pause(old)
        s.resume(replacement)
        assertNull(s.confirmBackground(old))
        assertFalse(s.pause(old))
        assertTrue(s.isForeground())
        assertEquals(true, s.end())
    }

    @Test fun sessionWithoutGaugesRecordsBackground() {
        val s = AutoLaunchDisplaySession()
        assertFalse(s.start())
        assertEquals(false, s.end())
        assertNull(s.end())
    }

    @Test fun earlyCarActivityResumeIsRetained() {
        val s = AutoLaunchDisplaySession()
        val token = Any()
        assertNull(s.resume(token))
        assertTrue(s.start())
        assertEquals(true, s.end())
    }
}
