package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class OverspeedPolicyTest {
    @Test fun thresholdAndHysteresisAreIndependentOfVisualThreshold() {
        val policy = OverspeedPolicy()
        assertFalse(policy.observe(55, 59.99, 5, true))
        assertTrue(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(55, 67.0, 5, true))
        assertFalse(policy.observe(55, 59.0, 5, true))
        assertNull(OverspeedPolicy.currentMph(55, 59.0, 5, OverspeedDisplayMode.ON, false))
        assertFalse(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(55, 58.0, 5, true))
        assertTrue(policy.observe(55, 60.0, 5, true))
    }

    @Test fun invalidDataCannotNotifyOrRearm() {
        val policy = OverspeedPolicy()
        assertTrue(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(null, 60.0, 5, true))
        assertFalse(policy.observe(55, null, 5, true))
        assertFalse(policy.observe(55, Double.NaN, 5, true))
        assertFalse(policy.observe(55, -1.0, 5, true))
        assertFalse(policy.observe(55, 60.0, 5, true))
        assertNull(OverspeedPolicy.currentMph(55, null, 5, OverspeedDisplayMode.ON, false))
        assertNull(OverspeedPolicy.currentMph(null, 60.0, 5, OverspeedDisplayMode.ON, false))
    }

    @Test fun changedLimitOrNewSessionCanNotify() {
        val policy = OverspeedPolicy()
        assertTrue(policy.observe(55, 65.0, 5, true))
        assertFalse(policy.observe(65, 65.0, 5, true))
        assertTrue(policy.observe(55, 65.0, 5, true))
        policy.reset()
        assertTrue(policy.observe(55, 65.0, 5, true))
    }

    @Test fun currentSpeedDisplayModesAndNotificationAreIndependent() {
        assertEquals(60, OverspeedPolicy.currentMph(55, 60.0, 5, OverspeedDisplayMode.ON, true))
        assertNull(OverspeedPolicy.currentMph(55, 60.0, 5, OverspeedDisplayMode.OFF, false))
        assertNull(OverspeedPolicy.currentMph(55, 60.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, true))
        assertEquals(60, OverspeedPolicy.currentMph(55, 60.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, false))
        val policy = OverspeedPolicy()
        assertFalse(policy.observe(55, 60.0, 5, false))
        assertFalse(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(55, 58.0, 5, true))
        assertTrue(policy.observe(55, 60.0, 5, true))
    }

    @Test fun nonDefaultAmountsAndBounds() {
        assertNull(OverspeedPolicy.currentMph(55, 60.0, 7, OverspeedDisplayMode.ON, false))
        assertEquals(62, OverspeedPolicy.currentMph(55, 62.0, 7, OverspeedDisplayMode.ON, false))
        assertEquals(56, OverspeedPolicy.currentMph(55, 56.0, 0, OverspeedDisplayMode.ON, false))
        assertNull(OverspeedPolicy.currentMph(55, 74.0, 21, OverspeedDisplayMode.ON, false))
    }
}
