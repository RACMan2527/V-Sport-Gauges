package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class OverspeedPolicyTest {
    @Test fun audibleAndVisualExcursionsUseTheSameHysteresis() {
        val policy = OverspeedPolicy()
        val display = OverspeedDisplayPolicy()
        fun sample(mph: Double, beep: Boolean, visible: Boolean) {
            assertEquals("beep at $mph", beep, policy.observe(55, mph, 5, true))
            assertEquals("display at $mph", visible,
                display.currentMph(55, mph, 5, OverspeedDisplayMode.ON, false) != null)
        }
        sample(59.99, false, false)
        sample(60.0, true, true)
        sample(67.0, false, true)
        sample(58.0, false, true)
        sample(60.0, false, true)
        sample(55.0, false, true)
        sample(60.0, false, true)
        sample(54.99, false, false)
        sample(55.0, false, false)
        sample(59.99, false, false)
        sample(60.0, true, true)
    }

    @Test fun invalidDataCannotNotifyOrRearm() {
        val policy = OverspeedPolicy()
        assertTrue(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(null, 60.0, 5, true))
        assertFalse(policy.observe(55, null, 5, true))
        assertFalse(policy.observe(55, Double.NaN, 5, true))
        assertFalse(policy.observe(55, -1.0, 5, true))
        assertFalse(policy.observe(55, 60.0, 5, true))
        assertNull(OverspeedDisplayPolicy().currentMph(55, null, 5, OverspeedDisplayMode.ON, false))
        assertNull(OverspeedDisplayPolicy().currentMph(null, 60.0, 5, OverspeedDisplayMode.ON, false))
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
        assertEquals(60, OverspeedDisplayPolicy().currentMph(55, 60.0, 5, OverspeedDisplayMode.ON, true))
        assertNull(OverspeedDisplayPolicy().currentMph(55, 60.0, 5, OverspeedDisplayMode.OFF, false))
        assertNull(OverspeedDisplayPolicy().currentMph(55, 60.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, true))
        assertEquals(60, OverspeedDisplayPolicy().currentMph(55, 60.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, false))
        val policy = OverspeedPolicy()
        assertFalse(policy.observe(55, 60.0, 5, false))
        assertFalse(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(55, 58.0, 5, true))
        assertFalse(policy.observe(55, 60.0, 5, true))
        assertFalse(policy.observe(55, 54.99, 5, true))
        assertTrue(policy.observe(55, 60.0, 5, true))
    }

    @Test fun nonDefaultAmountsAndBounds() {
        assertNull(OverspeedDisplayPolicy().currentMph(55, 60.0, 7, OverspeedDisplayMode.ON, false))
        assertEquals(62, OverspeedDisplayPolicy().currentMph(55, 62.0, 7, OverspeedDisplayMode.ON, false))
        assertEquals(56, OverspeedDisplayPolicy().currentMph(55, 56.0, 0, OverspeedDisplayMode.ON, false))
        assertNull(OverspeedDisplayPolicy().currentMph(55, 74.0, 21, OverspeedDisplayMode.ON, false))
    }

    @Test fun visualRemainsOpenAtAndAbovePostedLimitUntilActuallyBelow() {
        val display = OverspeedDisplayPolicy()
        fun speed(mph: Double) = display.currentMph(55, mph, 5, OverspeedDisplayMode.ON, false)
        assertNull(speed(59.99))
        assertEquals(60, speed(60.0))
        assertEquals(58, speed(58.0))
        assertEquals(55, speed(55.0))
        assertNull(speed(54.99))
        assertNull(speed(55.0))
        assertNull(speed(59.99))
        assertEquals(60, speed(60.0))
    }

    @Test fun visualResetsOnInvalidGpsOrLimitChangeOrAmountChange() {
        val display = OverspeedDisplayPolicy()
        fun speed(mph: Double?, limit: Int? = 55, amount: Int = 5) =
            display.currentMph(limit, mph, amount, OverspeedDisplayMode.ON, false)
        assertEquals(60, speed(60.0))
        assertNull(speed(null))
        assertNull(speed(58.0))
        assertEquals(60, speed(60.0))
        assertNull(speed(60.0, null))
        assertNull(speed(58.0))
        assertEquals(60, speed(60.0))
        assertNull(speed(60.0, 60))
        assertEquals(65, speed(65.0, 60))
        assertNull(speed(65.0, 60, 7))
        assertEquals(67, speed(67.0, 60, 7))
        display.reset()
        assertNull(speed(65.0, 60, 7))
    }

    @Test fun visualConditionalModeSuppressesWithoutEndingExcursionButOffResets() {
        val display = OverspeedDisplayPolicy()
        assertEquals(60, display.currentMph(55, 60.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, false))
        assertNull(display.currentMph(55, 58.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, true))
        assertEquals(58, display.currentMph(55, 58.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, false))
        assertNull(display.currentMph(55, 58.0, 5, OverspeedDisplayMode.OFF, false))
        assertNull(display.currentMph(55, 58.0, 5, OverspeedDisplayMode.ON, false))
    }

    @Test fun assumedLimitRespectsNotificationAndDeltaVisibilitySettings() {
        val assumed = 25
        assertFalse(OverspeedPolicy().observe(assumed, 30.0, 5, false))
        assertNull(OverspeedDisplayPolicy().currentMph(assumed, 30.0, 5, OverspeedDisplayMode.OFF, false))
        assertNull(OverspeedDisplayPolicy().currentMph(assumed, 30.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, true))
        assertEquals(30, OverspeedDisplayPolicy().currentMph(assumed, 30.0, 5, OverspeedDisplayMode.WITHOUT_DELTA, false))
        val policy = OverspeedPolicy()
        assertTrue(policy.observe(assumed, 30.0, 5, true))
        assertFalse(policy.observe(assumed, 31.0, 5, true))
        assertFalse(policy.observe(assumed, 25.0, 5, true))
        assertFalse(policy.observe(assumed, 30.0, 5, true))
        assertFalse(policy.observe(assumed, 24.99, 5, true))
        assertTrue(policy.observe(assumed, 30.0, 5, true))
        assertFalse(policy.observe(35, 31.0, 5, true))
        assertTrue(policy.observe(35, 40.0, 5, true))
    }

}
