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
}
