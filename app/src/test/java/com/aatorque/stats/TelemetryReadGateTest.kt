package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class TelemetryReadGateTest {
    @Test fun readerGateDrainsAndRejectsNewReadersUntilResume() {
        assertTrue(TelemetryReadGate.enter())
        try {
            assertTrue(TelemetryReadGate.begin())
            assertFalse(TelemetryReadGate.begin())
            assertFalse(TelemetryReadGate.idle())
            var admitted = true
            val other = Thread {
                admitted = TelemetryReadGate.enter()
                if (admitted) TelemetryReadGate.leave()
            }
            other.start(); other.join()
            assertFalse(admitted)
        } finally {
            TelemetryReadGate.leave()
            assertTrue(TelemetryReadGate.idle())
            TelemetryReadGate.end()
        }
        assertTrue(TelemetryReadGate.enter())
        TelemetryReadGate.leave()
    }
    @Test fun inferredShutdownBlocksRecoveryWithoutBlockingUnknownStartup() {
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.OFF, false, true))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.OFF, false, false))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.UNKNOWN, true, false))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.DISCONNECTED, false, false))
        assertTrue(RecoveryEngineEligibility.permits(EngineState.State.UNKNOWN, false, false))
        assertTrue(RecoveryEngineEligibility.permits(EngineState.State.RUNNING, false, false))
    }

}
