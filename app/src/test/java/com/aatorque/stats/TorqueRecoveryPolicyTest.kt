package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class TorqueRecoveryPolicyTest {
    private val p = TorqueRecoveryPolicy()
    private fun tick(t: Long, fault: Boolean = true, correlated: Boolean = true,
                     powered: Boolean = true, eligible: Boolean = true,
                     connected: Boolean = true, busy: Boolean = false) =
        p.update(t, powered, eligible, connected, fault, correlated, busy)

    @Test fun sustainedCorrelatedFailureEscalatesOnceInOrder() {
        assertNull(tick(0))
        assertNull(tick(29_999))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(30_000))
        assertNull(tick(74_999))
        assertEquals(TorqueRecoveryPolicy.Step.REBIND, tick(75_000))
        assertEquals(TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER, tick(120_000))
        assertEquals(TorqueRecoveryPolicy.Step.RESTART_TORQUE, tick(165_000))
        assertNull(tick(600_000))
    }

    @Test fun isolatedPidIsNeverReasonToResetTransport() {
        assertNull(tick(0, correlated = false))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(30_000, correlated = false))
        assertNull(tick(75_000, correlated = false))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(150_000, correlated = false))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(270_000, correlated = false))
        assertNull(tick(500_000, correlated = false))
        assertNull(tick(501_000))
        assertNull(tick(530_999))
        assertEquals(TorqueRecoveryPolicy.Step.REBIND, tick(531_000))
    }

    @Test fun healthyIntervalRearmsSoftRecoveryButNotHardResets() {
        tick(0); tick(30_000); tick(75_000); tick(120_000); tick(165_000)
        tick(200_000, fault = false)
        tick(260_000, fault = false)
        tick(261_000)
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(291_000))
        assertEquals(TorqueRecoveryPolicy.Step.REBIND, tick(336_000))
        assertNull(tick(381_000))
        assertNull(tick(426_000))
        assertNull(tick(900_000))
    }

    @Test fun ineligiblePowerOffOrBusyNeverEscalates() {
        tick(0)
        assertNull(tick(30_000, eligible = false))
        assertNull(tick(60_000, connected = false))
        assertNull(tick(90_000, busy = true))
        assertNull(tick(120_000))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(150_000))
        assertNull(tick(210_000, powered = false))
        assertNull(tick(240_000, powered = false))
        assertNull(tick(250_000))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(280_000))
    }

    @Test fun failedDrainOrUncertainLockStopsEscalation() {
        tick(0); tick(30_000); tick(75_000)
        p.abandon()
        assertNull(tick(120_000))
        assertNull(tick(600_000))
    }

    @Test fun disconnectedFallbackOnlyAfterInterruptedRecoveryAndCooldown() {
        assertNull(p.linkLostFallback(100_000, true, false))
        tick(0); tick(30_000); tick(75_000)
        assertNull(p.linkLostFallback(119_999, true, false))
        assertNull(p.linkLostFallback(120_000, false, false))
        assertEquals(TorqueRecoveryPolicy.Step.RESTART_TORQUE, p.linkLostFallback(120_000, true, false))
        assertNull(p.linkLostFallback(300_000, true, false))
    }

    private fun targets(t: Long, core: Set<String> = emptySet(), custom: Set<String> = emptySet(),
                        gauge: Set<String> = emptySet(), busy: Boolean = false) =
        p.updateTargets(t, true, true, true, core, custom, gauge, busy)

    @Test fun postQueenTripTimeStartupNeverRequestsGlobalRecovery() {
        assertNull(targets(0, core = setOf("04,0", "0c,0", "0d,0", "49,0")))
        assertNull(targets(9300, gauge = setOf("ff1266,0")))
        assertNull(targets(31000, gauge = setOf("ff1266,0")))
        assertNull(targets(61000, gauge = setOf("ff1266,0")))
        assertNull(targets(180000, gauge = setOf("ff1266,0", "ff1204,0")))
    }

    @Test fun rotatingMissingSensorsCannotInheritAnotherSensorsTimer() {
        assertNull(targets(0, core = setOf("04,0", "0c,0")))
        assertNull(targets(20000, core = setOf("0d,0", "49,0")))
        assertNull(targets(30000, core = setOf("0d,0", "49,0")))
        assertNull(targets(49999, core = setOf("0d,0", "49,0")))
        assertEquals(TorqueRecoveryPolicy.TargetedAction(TorqueRecoveryPolicy.Step.REFRESH, setOf("0d,0", "49,0")),
            targets(50000, core = setOf("0d,0", "49,0")))
    }

    @Test fun rotatingCorrelatedCompanionsDoNotEscalateAnIsolatedCoreFault() {
        assertNull(targets(0, core = setOf("0c,0", "04,0")))
        assertNull(targets(20000, core = setOf("0c,0", "0d,0")))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, targets(30000, core = setOf("0c,0", "0d,0"))?.step)
        assertNull(targets(40000, core = setOf("0c,0", "49,0")))
        assertNull(targets(60000, core = setOf("0c,0", "04,0")))
        assertNull(targets(75000, core = setOf("0c,0", "04,0")))
        assertEquals(TorqueRecoveryPolicy.Step.REBIND, targets(90000, core = setOf("0c,0", "04,0"))?.step)
    }

    @Test fun genuinePersistentCustomFreezeMayRecoverButCannotLoop() {
        val pids = setOf("e15b07,-2138499810", "e1a236,1880094478")
        assertNull(targets(0, custom = pids))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, targets(30000, custom = pids)?.step)
        assertEquals(TorqueRecoveryPolicy.Step.REBIND, targets(75000, custom = pids)?.step)
        assertNull(targets(80000, custom = pids, busy = true))
        assertNull(targets(85000, custom = pids))
        assertEquals(TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER, targets(120000, custom = pids)?.step)
        assertNull(targets(130000, custom = pids))
        assertEquals(TorqueRecoveryPolicy.Step.RESTART_TORQUE, targets(165000, custom = pids)?.step)
        assertNull(targets(175000, custom = pids))
        assertNull(targets(300000, custom = pids))
        assertNull(targets(900000, custom = pids))
    }

    @Test fun unrelatedGaugeFailureStartsItsOwnIncidentWithSoftRefresh() {
        assertNull(targets(0, gauge = setOf("221000,0")))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, targets(30000, gauge = setOf("221000,0"))?.step)
        val pids = setOf("e15b07,-2138499810", "e1a236,1880094478")
        assertNull(targets(45000, custom = pids))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, targets(75000, custom = pids)?.step)
    }

    @Test fun adapterLockOwnershipAndPowerGuard() {
        val releases = mutableListOf<Boolean>()
        val denied = TorqueAdapterReset.perform({ -2 }, { releases.add(it); true }, { true })
        assertFalse(denied.safeToContinue)
        assertTrue(releases.isEmpty())
        val powerLost = TorqueAdapterReset.perform({ 0 }, { releases.add(it); true }, { false })
        assertTrue(powerLost.safeToContinue)
        assertEquals(listOf(false), releases)
        val success = TorqueAdapterReset.perform({ 0 }, { releases.add(it); true }, { true })
        assertTrue(success.safeToContinue)
        assertEquals(listOf(false, true), releases)
        assertFalse(TorqueAdapterReset.perform({ 0 }, { false }, { true }).safeToContinue)
    }

    @Test fun exclusiveLockReleasedEvenWhenEligibilityCheckThrows() {
        var released = false
        try {
            TorqueAdapterReset.perform({ 0 }, { reset -> assertFalse(reset); released = true; true },
                { throw IllegalStateException("simulated cancellation") })
            fail("Expected exception")
        } catch (_: IllegalStateException) { assertTrue(released) }
    }

    @Test fun readerGateDrainsAndRejectsNewReadersUntilResume() {
        assertTrue(TorqueRecoveryGate.enter())
        try {
            assertTrue(TorqueRecoveryGate.begin())
            assertFalse(TorqueRecoveryGate.begin())
            assertFalse(TorqueRecoveryGate.idle())
            var admitted = true
            val other = Thread {
                admitted = TorqueRecoveryGate.enter()
                if (admitted) TorqueRecoveryGate.leave()
            }
            other.start(); other.join()
            assertFalse(admitted)
        } finally {
            TorqueRecoveryGate.leave()
            assertTrue(TorqueRecoveryGate.idle())
            TorqueRecoveryGate.end()
        }
        assertTrue(TorqueRecoveryGate.enter())
        TorqueRecoveryGate.leave()
    }
    @Test fun confirmedVehicleBoundaryRearmsIncidentFromSoftRefresh() {
        tick(0); tick(30_000); tick(75_000); tick(120_000)
        p.vehicleSessionEnded()
        assertNull(p.linkLostFallback(150_000, true, false))
        assertNull(tick(155_000))
        assertNull(tick(184_999))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, tick(185_000))
    }

    @Test fun shutdownAndUnqualifiedStartupBlockRecoveryButEstablishedLossDoesNot() {
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.OFF, false, true, true))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.OFF, false, false, true))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.UNKNOWN, true, false, true))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.DISCONNECTED, false, false, true))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.UNKNOWN, false, false, false))
        assertFalse(RecoveryEngineEligibility.permits(EngineState.State.RUNNING, false, false, false))
        assertTrue(RecoveryEngineEligibility.permits(EngineState.State.UNKNOWN, false, false, true))
        assertTrue(RecoveryEngineEligibility.permits(EngineState.State.RUNNING, false, false, true))
    }

}
