package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AplSaveAttentionTest {
    @Test fun unreadSaveSurvivesReadinessChanges() {
        for (state in AplRecorder.State.values()) {
            assertEquals(state != AplRecorder.State.RECORDING, HeaderStatus.aplSavePulse(state, true))
            assertFalse(HeaderStatus.aplSavePulse(state, false))
        }
    }

    @Test fun fadesUsingExistingHeaderCadence() {
        assertEquals(1f, HeaderStatus.pulseAlpha(0), 0.001f)
        assertEquals(0.3f, HeaderStatus.pulseAlpha(800), 0.001f)
        assertEquals(1f, HeaderStatus.pulseAlpha(1600), 0.001f)
    }
}
