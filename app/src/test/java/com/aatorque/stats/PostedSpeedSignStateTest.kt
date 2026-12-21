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
}
