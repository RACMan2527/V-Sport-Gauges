package com.aatorque.stats

import org.junit.Assert.assertTrue
import org.junit.Test

class QueenUpdateShutdownTest {
    @Test fun temporaryTorqueCompatibilityModeSuppressesForceRestart() {
        assertTrue(QueenUpdateShutdown.torqueForceRestartSuppressedForTest())
    }
}
