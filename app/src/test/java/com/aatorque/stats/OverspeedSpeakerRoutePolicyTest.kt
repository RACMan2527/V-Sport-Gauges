package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class OverspeedSpeakerRoutePolicyTest {
    @Test fun onlyRequestedHandsetSpeakerMayPlay() {
        assertTrue(OverspeedSpeakerRoutePolicy.mayStart(9, 9, 2, 100, 6000))
        for (type in listOf(1, 7, 8, 25)) {
            assertFalse(OverspeedSpeakerRoutePolicy.mayStart(9, 9, type, 100, 6000))
        }
        assertFalse(OverspeedSpeakerRoutePolicy.mayStart(9, null, null, 100, 6000))
        assertFalse(OverspeedSpeakerRoutePolicy.mayStart(9, 10, 2, 100, 6000))
        assertFalse(OverspeedSpeakerRoutePolicy.mayStart(9, 9, 2, 6000, 6000))
    }
    @Test fun rejectsRouteChangeDuringPlayback() {
        assertTrue(OverspeedSpeakerRoutePolicy.matches(9, 9, 2))
        assertFalse(OverspeedSpeakerRoutePolicy.matches(9, 9, 25))
        assertFalse(OverspeedSpeakerRoutePolicy.matches(9, null, null))
    }
}
