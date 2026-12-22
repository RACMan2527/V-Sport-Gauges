package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PostedSpeedSignStateTest {
    @Test fun warningRequiresFailedDownloadAndUncoveredPosition() {
        assertTrue(PostedSpeedSignState.showWarning(false,true,false,true))
        assertFalse(PostedSpeedSignState.showWarning(false,true,false,false))
        assertFalse(PostedSpeedSignState.showWarning(false,false,false,true))
        assertFalse(PostedSpeedSignState.showWarning(false,true,true,true))
    }
    @Test fun confirmedLimitTakesPriority() {
        assertFalse(PostedSpeedSignState.showWarning(true,true,false,true))
        assertFalse(PostedSpeedSignState.showWarning(true,false,false,true))
    }

    @Test fun fallbackOnlyAfterFreshCompletedMissingLookup() {
        assertEquals(25, PostedSpeedSignState.assumedLimit(true, false, true, true, 4000L, 1000L))
        assertEquals(25, PostedSpeedSignState.assumedLimit(true, false, true, true, 4500L, 1000L))
        assertNull(PostedSpeedSignState.assumedLimit(true, false, true, true, 4501L, 1000L))
        assertNull(PostedSpeedSignState.assumedLimit(true, false, true, true, 4000L, -1L))
        assertNull(PostedSpeedSignState.assumedLimit(true, false, true, true, 4000L, 4001L))
    }

    @Test fun fallbackNeverOverridesRealLimitOrMissingPositionOrCoverage() {
        assertNull(PostedSpeedSignState.assumedLimit(false, false, true, true, 4000L, 4000L))
        assertNull(PostedSpeedSignState.assumedLimit(true, true, true, true, 4000L, 4000L))
        assertNull(PostedSpeedSignState.assumedLimit(true, false, false, true, 4000L, 4000L))
        assertNull(PostedSpeedSignState.assumedLimit(true, false, true, false, 4000L, 4000L))
    }

    @Test fun assumedLimitSuppliesTheSameEffectiveLimitToAlertsAndDelta() {
        val assumed = PostedSpeedSignState.assumedLimit(true, false, true, true, 4000L, 4000L)
        val sign = SpeedLimitController.SignState(null, false, 30.0, assumed, 4000L)
        assertEquals(25, sign.effectiveLimitMph)
        val reading = requireNotNull(sign.deltaReading())
        assertTrue(reading.assumed)
        assertEquals(4000L, reading.fixMs)
        assertEquals(5.0, reading.deltaMph!!, 0.0)
        // The actual virtual PID still subtracts the limit from validated OBD speed.
        assertEquals(7.0, 32.0 - reading.postedMph, 0.0)
        assertTrue(OverspeedPolicy().observe(sign.effectiveLimitMph, sign.currentMph, 5, true))
        val display = OverspeedDisplayPolicy()
        assertEquals(30, display.currentMph(sign.effectiveLimitMph, sign.currentMph, 5, OverspeedDisplayMode.ON, false))
        assertEquals(27, display.currentMph(sign.effectiveLimitMph, 27.0, 5, OverspeedDisplayMode.ON, false))
        assertEquals(25, display.currentMph(sign.effectiveLimitMph, 25.0, 5, OverspeedDisplayMode.ON, false))
        assertNull(display.currentMph(sign.effectiveLimitMph, 24.99, 5, OverspeedDisplayMode.ON, false))
    }

    @Test fun invalidOrDisabledFallbackSuppliesNoLimitToAnyConsumer() {
        val invalidCases = listOf(
            PostedSpeedSignState.assumedLimit(false, false, true, true, 4000L, 4000L),
            PostedSpeedSignState.assumedLimit(true, false, false, true, 4000L, 4000L),
            PostedSpeedSignState.assumedLimit(true, false, true, false, 4000L, 4000L),
            PostedSpeedSignState.assumedLimit(true, false, true, true, 7501L, 4000L)
        )
        for (assumed in invalidCases) {
            val sign = SpeedLimitController.SignState(null, false, null, assumed)
            assertNull(sign.effectiveLimitMph)
            assertNull(sign.deltaReading())
            assertFalse(OverspeedPolicy().observe(sign.effectiveLimitMph, sign.currentMph, 5, true))
        }
    }

    @Test fun confirmedReadingAlwaysTakesPriorityAndIsNotAssumed() {
        val confirmed = SpeedLimitController.Reading(35, -5.0, 4000L)
        val sign = SpeedLimitController.SignState(confirmed, false, 30.0)
        assertEquals(35, sign.effectiveLimitMph)
        assertSame(confirmed, sign.deltaReading())
        assertFalse(requireNotNull(sign.deltaReading()).assumed)
        assertFalse(OverspeedPolicy().observe(sign.effectiveLimitMph, sign.currentMph, 5, true))
    }

    @Test fun assumedPositionWithoutGpsSpeedNeverTriggersAudioOrOverlay() {
        val sign = SpeedLimitController.SignState(null, false, null, 25, 4000L)
        assertFalse(OverspeedPolicy().observe(sign.effectiveLimitMph, sign.currentMph, 5, true))
        assertNull(OverspeedDisplayPolicy().currentMph(sign.effectiveLimitMph, sign.currentMph, 5, OverspeedDisplayMode.ON, false))
        // A valid position and OBD speed can still support the independent delta PID.
        assertEquals(25, sign.deltaReading()?.postedMph)
    }

}
