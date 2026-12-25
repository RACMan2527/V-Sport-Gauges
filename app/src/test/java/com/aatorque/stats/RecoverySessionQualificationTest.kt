package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RecoverySessionQualificationTest {
    private val gate = RecoveryMotionGate()
    private val policy = TorqueRecoveryPolicy()
    private val core = CorePidInventory.ids
    private val customs = setOf("e15b07,-2138499810", "e1a236,1880094478",
        "22199a,65", "221c1b,-318725782")
    private val unknown = EngineState.State.UNKNOWN
    private val running = EngineState.State.RUNNING

    private fun step(t: Long, motion: Long?, engine: EngineState.State = unknown,
                     powered: Boolean = true, acc: Boolean = false,
                     missingCore: Set<String> = core, custom: Set<String> = emptySet()):
        TorqueRecoveryPolicy.TargetedAction? {
        gate.observe(t, powered, motion)
        return policy.updateTargets(t, powered,
            RecoveryEngineEligibility.permits(engine, acc, false, gate.qualified),
            true, missingCore, custom, custom, false)
    }

    @Test fun remoteStartOrStationaryKeyOnNeverArmsEvenWithRunningEngine() {
        for (t in 0L..360_000L step 1000L) {
            assertNull(step(t, null, if (t < 183_000L) unknown else running))
            assertFalse(gate.qualified)
        }
    }

    @Test fun movementRequiresFiveSecondsOfDistinctContinuousFreshFixes() {
        for (t in 0L..4000L step 1000L) {
            assertNull(step(t, t))
            assertFalse(gate.qualified)
        }
        assertNull(step(5000, 5000))
        assertTrue(gate.qualified)
        for (t in 6000L..34_000L step 1000L) assertNull(step(t, t))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, step(35_000, 35_000)?.step)
    }

    @Test fun staleRepeatedOrInterruptedGpsDoesNotQualify() {
        for (t in 0L..10_000L step 1000L) assertNull(step(t, 0))
        assertFalse(gate.qualified)
        step(11_000, 11_000)
        step(12_000, 12_000)
        step(16_000, 16_000) // gap breaks the streak
        step(17_000, 17_000)
        assertFalse(gate.qualified)
        step(18_000, null)
        assertFalse(gate.qualified)
    }

    @Test fun stopImmediatelyDisarmsEvenAfterLongDriveAndRestartsFaultTimer() {
        for (t in 0L..33_000L step 1000L) assertNull(step(t, t))
        assertTrue(gate.qualified)
        assertNull(step(34_000, null, running))
        assertFalse(gate.qualified)
        for (t in 35_000L..120_000L step 1000L) assertNull(step(t, null, running))
        for (t in 121_000L..155_000L step 1000L) assertNull(step(t, t))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, step(156_000, 156_000)?.step)
    }

    @Test fun movingCustomFreezeStillTargetsOnlyCustoms() {
        for (t in 0L..34_000L step 1000L)
            assertNull(step(t, t, running, missingCore = emptySet(), custom = customs))
        val action = step(35_000, 35_000, running, missingCore = emptySet(), custom = customs)
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, action?.step)
        assertEquals(customs, action?.targets)
        for (t in 36_000L..79_000L step 1000L)
            assertNull(step(t, t, running, missingCore = emptySet(), custom = customs))
        assertEquals(TorqueRecoveryPolicy.Step.REBIND,
            step(80_000, 80_000, running, missingCore = emptySet(), custom = customs)?.step)
    }

    @Test fun noFurtherEscalationWhileStoppedAfterRefresh() {
        for (t in 0L..34_000L step 1000L) assertNull(step(t, t))
        assertEquals(TorqueRecoveryPolicy.Step.REFRESH, step(35_000, 35_000)?.step)
        for (t in 36_000L..120_000L step 1000L) assertNull(step(t, null))
        assertFalse(gate.qualified)
        assertNull(policy.linkLostFallback(120_000, gate.qualified, false))
    }

    @Test fun offAccPowerLossAndDerivedOnlyFaultsCannotInitiateRecovery() {
        for (t in 0L..60_000L step 1000L) assertNull(step(t, t, EngineState.State.OFF))
        for (t in 61_000L..120_000L step 1000L) assertNull(step(t, t, running, acc = true))
        assertNull(step(121_000, 121_000, running, powered = false))
        assertFalse(gate.qualified)
        val derived = setOf("ff1266,0", "ff1204,0")
        for (t in 122_000L..300_000L step 1000L)
            assertNull(step(t, t, running, missingCore = emptySet(), custom = derived))
        assertTrue(gate.qualified)
    }
}
