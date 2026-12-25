package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RecoverySessionQualificationTest {
    private val q = RecoverySessionQualification()
    private val p = TorqueRecoveryPolicy()
    private val core = CorePidInventory.ids
    private val custom = setOf("e15b07,-2138499810", "e1a236,1880094478",
        "22199a,65", "221c1b,-318725782")
    private val unknown = EngineState.State.UNKNOWN
    private val running = EngineState.State.RUNNING
    private val refresh = TorqueRecoveryPolicy.Step.REFRESH
    private val rebind = TorqueRecoveryPolicy.Step.REBIND

    private fun tick(t: Long, engine: EngineState.State = unknown,
                     ready: Boolean = false, rpm: Boolean = false, motion: Long? = null,
                     powered: Boolean = true, stopped: Boolean = false,
                     missingCore: Set<String> = core, missingCustom: Set<String> = emptySet()):
        TorqueRecoveryPolicy.TargetedAction? {
        q.observe(t, powered, engine, stopped, ready, rpm, motion)
        return p.updateTargets(t, powered,
            RecoveryEngineEligibility.permits(engine, stopped, false, q.qualified),
            true, missingCore, missingCustom, missingCustom, false)
    }

    @Test fun dec24RemoteStartNeverAccumulatesRecoveryTimeBeforeKeyOn() {
        // ECU contact 18:06:24; fresh RPM at 18:09:27; all core at 18:09:30.
        for (t in 0L..182_000L step 1000L) assertNull(tick(t))
        assertFalse(q.qualified)
        assertNull(tick(183_000, running, rpm = true))
        assertFalse(q.qualified)
        assertNull(tick(186_000, running, ready = true, rpm = true, missingCore = emptySet()))
        assertEquals(RecoverySessionQualification.Source.STANDARD_CORE, q.source)
        assertNull(tick(196_000, running, ready = true, rpm = true, missingCore = emptySet()))
        // A genuine subsequent fault gets a new 30s timer, not the remote-start timer.
        assertNull(tick(200_000))
        assertNull(tick(229_999))
        assertEquals(refresh, tick(230_000)?.step)
    }

    @Test fun dec21RuntimeOnlyRunningDoesNotArmRecovery() {
        for (t in 0L..245_000L step 1000L) assertNull(tick(t))
        // Runtime advanced and classified RUNNING before any core source was current.
        for (t in 246_000L..280_000L step 1000L) assertNull(tick(t, running))
        assertFalse(q.qualified)
        assertNull(tick(281_000, running, true, true, missingCore = emptySet()))
        assertTrue(q.qualified)
    }

    @Test fun dec22FreshStandardPidsWithFrozenCustomsStillRecover() {
        assertNull(tick(0, running, true, true, missingCore = emptySet(), missingCustom = custom))
        assertTrue(q.qualified)
        assertNull(tick(29_999, running, true, true, missingCore = emptySet(), missingCustom = custom))
        val action = tick(30_000, running, true, true, missingCore = emptySet(), missingCustom = custom)
        assertEquals(refresh, action?.step)
        assertEquals(custom, action?.targets)
        assertEquals(rebind, tick(75_000, running, true, true, missingCore = emptySet(), missingCustom = custom)?.step)
    }

    @Test fun completeLossAfterNormalDeliveryStillRecoversWhileUnknown() {
        assertNull(tick(0, running, true, true, missingCore = emptySet()))
        assertNull(tick(1000))
        assertNull(tick(30_999))
        assertEquals(refresh, tick(31_000)?.step)
        assertEquals(rebind, tick(76_000)?.step)
        // Own bounded rebind failure retains admission for the link-lost fallback.
        q.disconnected(preserveForOwnRecovery = true)
        assertTrue(q.qualified)
        assertEquals(TorqueRecoveryPolicy.Step.RESTART_TORQUE, p.linkLostFallback(121_000, q.qualified, false))
        q.disconnected(preserveForOwnRecovery = false)
        assertFalse(q.qualified)
        assertNull(tick(180_000))
    }

    @Test fun completeStartupFailureCanQualifyThroughDistinctFreshMotion() {
        assertNull(tick(1000, motion = 1000))
        assertNull(tick(2000, motion = 1000)) // Same fix must not count twice.
        assertFalse(q.qualified)
        assertNull(tick(3000, motion = 3000))
        assertEquals(RecoverySessionQualification.Source.GPS_MOVEMENT, q.source)
        assertNull(tick(32_999))
        assertEquals(refresh, tick(33_000)?.step)
    }

    @Test fun staleOrIntermittentMotionAndRuntimeAloneRemainUnqualified() {
        assertNull(tick(10_000, running, motion = 1000))
        assertNull(tick(11_000, running, motion = 11_000))
        assertNull(tick(12_000, running)) // Lost precise movement.
        assertNull(tick(17_000, running, motion = 17_000))
        assertFalse(q.qualified)
        assertNull(tick(24_000, running, motion = 24_000)) // Non-contiguous.
        assertFalse(q.qualified)
        assertNull(tick(300_000, running))
        assertFalse(q.qualified)
    }

    @Test fun accOffAndPowerLossClearQualificationEvenWithMotion() {
        tick(0, running, true, true, missingCore = emptySet())
        assertTrue(q.qualified)
        assertNull(tick(1000, running, true, true, motion = 1000, stopped = true))
        assertFalse(q.qualified)
        assertNull(tick(2000, running, true, true, missingCore = emptySet()))
        assertNull(tick(3000, EngineState.State.OFF, motion = 3000))
        assertFalse(q.qualified)
        tick(4000, running, true, true, missingCore = emptySet())
        assertTrue(q.qualified)
        assertNull(tick(5000, running, true, true, powered = false))
        assertFalse(q.qualified)
        assertNull(tick(60_000))
        assertFalse(q.qualified)
    }

    @Test fun derivedOnlyFaultDoesNotTriggerRecoveryAfterQualification() {
        val derived = setOf("ff1266,0", "ff1204,0")
        for (t in 0L..180_000L step 1000L)
            assertNull(tick(t, running, true, true, missingCore = emptySet(), missingCustom = derived))
        assertTrue(q.qualified)
    }
}
