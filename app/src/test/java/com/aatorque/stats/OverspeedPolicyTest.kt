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
        sample(59.49, false, false)
        sample(60.0, true, true)
        sample(67.0, false, true)
        sample(58.0, false, true)
        sample(60.0, false, true)
        sample(55.0, false, true)
        sample(60.0, false, true)
        sample(54.99, false, false)
        sample(55.0, false, false)
        sample(59.49, false, false)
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

    @Test fun limitChangesDoNotRestartAnActiveExcursion() {
        val policy = OverspeedPolicy()
        val display = OverspeedDisplayPolicy()
        fun sample(limit: Int, speed: Double, beep: Boolean, visible: Boolean) {
            assertEquals("beep: $speed in $limit", beep, policy.observe(limit, speed, 5, true))
            assertEquals("overlay: $speed in $limit", visible,
                display.currentMph(limit, speed, 5, OverspeedDisplayMode.ON, false) != null)
        }
        sample(55, 65.0, true, true)
        sample(45, 65.0, false, true) // lower limit
        sample(60, 65.0, false, true) // higher, still at entry threshold
        sample(60, 62.0, false, true) // hysteresis band
        sample(65, 65.0, false, true) // exactly at the new limit
        sample(70, 65.0, false, false) // genuinely below the new limit
        sample(70, 75.0, true, true)  // new excursion
        sample(75, 74.99, false, false)
        sample(65, 74.99, true, true) // lower limit starts a new excursion
        policy.reset()
        assertTrue(policy.observe(65, 75.0, 5, true))
    }

    @Test fun lowerLimitTriggersAFirstAlertOnlyWhenItReachesAllowance() {
        val policy = OverspeedPolicy()
        val display = OverspeedDisplayPolicy()
        assertFalse(policy.observe(65, 63.0, 5, true))
        assertNull(display.currentMph(65, 63.0, 5, OverspeedDisplayMode.ON, false))
        assertFalse(policy.observe(60, 63.0, 5, true))
        assertNull(display.currentMph(60, 63.0, 5, OverspeedDisplayMode.ON, false))
        assertTrue(policy.observe(55, 63.0, 5, true))
        assertEquals(63, display.currentMph(55, 63.0, 5, OverspeedDisplayMode.ON, false))
        assertFalse(policy.observe(50, 63.0, 5, true))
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
        assertNull(speed(59.49))
        assertEquals(60, speed(60.0))
        assertEquals(58, speed(58.0))
        assertEquals(55, speed(55.0))
        assertNull(speed(54.99))
        assertNull(speed(55.0))
        assertNull(speed(59.49))
        assertEquals(60, speed(60.0))
    }

    @Test fun transitionGapHidesSpeedButPreservesExcursionWithinSession() {
        val policy = OverspeedPolicy()
        val display = OverspeedDisplayPolicy()
        fun speed(mph: Double?, limit: Int? = 55, amount: Int = 5, session: Long = 10L) =
            display.currentMph(limit, mph, amount, OverspeedDisplayMode.ON, false, session)
        assertTrue(policy.observe(55, 65.0, 5, true))
        assertEquals(65, speed(65.0))
        assertFalse(policy.observe(55, null, 5, true))
        assertNull(speed(null))
        assertFalse(policy.observe(null, 62.0, 5, true))
        assertNull(speed(62.0, null))
        assertFalse(policy.observe(60, 62.0, 5, true))
        assertEquals(62, speed(62.0, 60))
        assertFalse(policy.observe(60, 62.0, 7, true))
        assertEquals(62, speed(62.0, 60, 7))
        assertFalse(policy.observe(60, 67.0, 7, true))
        assertEquals(67, speed(67.0, 60, 7))
        // Only a new session or explicit display reset clears without a valid speed.
        assertNull(speed(62.0, 60, 7, session = 11L))
        assertEquals(67, speed(67.0, 60, 7, session = 11L))
        display.reset()
        assertNull(speed(62.0, 60, 7, session = 11L))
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
        // A confirmed lower limit replacing an assumed limit is not a new excursion.
        assertFalse(policy.observe(20, 30.0, 5, true))
        assertFalse(policy.observe(25, 30.0, 5, true))
        assertFalse(policy.observe(35, 31.0, 5, true))
        assertTrue(policy.observe(35, 40.0, 5, true))
    }

    @Test fun entryMatchesDisplayedWholeMphForSoundAndOverlay() {
        // Both the float conversion from GPS and ordinary fractional speeds
        // can display 40 while the underlying value is slightly below 40.
        for (mph in listOf(39.5, 39.99, 39.999999, 40.0, 40.49, 41.0)) {
            val audio = OverspeedPolicy()
            val overlay = OverspeedDisplayPolicy()
            assertFalse(audio.observe(35, 39.49, 5, true))
            assertNull(overlay.currentMph(35, 39.49, 5, OverspeedDisplayMode.ON, false))
            assertTrue("entry at $mph", audio.observe(35, mph, 5, true))
            assertEquals(if (mph >= 40.5) 41 else 40, overlay.currentMph(35, mph, 5, OverspeedDisplayMode.ON, false))
            assertFalse(audio.observe(35, 40.0, 5, true))
            assertEquals(35, overlay.currentMph(35, 35.0, 5, OverspeedDisplayMode.ON, false))
            assertFalse(audio.observe(35, 34.99, 5, true))
            assertNull(overlay.currentMph(35, 34.99, 5, OverspeedDisplayMode.ON, false))
            assertTrue(audio.observe(35, 39.5, 5, true))
            assertEquals(40, overlay.currentMph(35, 39.5, 5, OverspeedDisplayMode.ON, false))
        }
    }

    @Test fun roundedEntryWorksForAssumedLimitAndNondefaultAllowance() {
        assertFalse(OverspeedPolicy().observe(25, 29.49, 5, true))
        assertTrue(OverspeedPolicy().observe(25, 29.5, 5, true))
        assertEquals(30, OverspeedDisplayPolicy().currentMph(25, 29.5, 5, OverspeedDisplayMode.ON, false))
        assertFalse(OverspeedPolicy().observe(35, 36.49, 2, true))
        assertTrue(OverspeedPolicy().observe(35, 36.5, 2, true))
        assertEquals(37, OverspeedDisplayPolicy().currentMph(35, 36.5, 2, OverspeedDisplayMode.ON, false))
    }
}
