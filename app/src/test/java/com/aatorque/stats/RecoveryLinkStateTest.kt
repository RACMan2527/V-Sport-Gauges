package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RecoveryLinkStateTest {
    private val state = RecoveryLinkState()
    private val baseline = mapOf("0c,0" to 100L)
    private fun begin(step: TorqueRecoveryPolicy.Step = TorqueRecoveryPolicy.Step.REFRESH) =
        state.begin(RecoveryLinkState.Attempt(1L, step, 0L, baseline))
    private fun healthy() {
        assertFalse(state.delivery(1000L, true))
        assertFalse(state.delivery(10999L, true))
        assertTrue(state.delivery(11000L, true))
    }

    @Test fun successfulRecoveryLatchesUntilDiagnostics() {
        begin()
        assertEquals(RecoveryLinkState.State.AMBER, state.state)
        healthy()
        assertEquals(RecoveryLinkState.State.GREEN, state.state)
        assertFalse(state.delivery(20000L, true))
        state.acknowledge()
        assertEquals(RecoveryLinkState.State.NONE, state.state)
    }

    @Test fun greenSurvivesTransportReconnectButClearsAtNextVehicleSession() {
        begin()
        healthy()
        state.interrupted()
        state.session(false, false)
        state.session(false, true)
        assertEquals(RecoveryLinkState.State.GREEN, state.state)
        state.session(true, false)
        assertEquals(RecoveryLinkState.State.NONE, state.visible(false, true))
        assertEquals(RecoveryLinkState.State.GREEN, state.state)
        state.session(false, true)
        assertEquals(RecoveryLinkState.State.NONE, state.state)
    }

    @Test fun restartFailureLatchesRedAndLateDeliveryTurnsGreen() {
        begin(TorqueRecoveryPolicy.Step.RESTART_TORQUE)
        state.restartRequested()
        state.exhausted("timeout")
        state.acknowledge()
        assertEquals(RecoveryLinkState.State.RED, state.state)
        assertEquals(RecoveryLinkState.State.NONE, state.visible(true, true))
        assertEquals(RecoveryLinkState.State.RED, state.visible(false, false))
        healthy()
        assertEquals(RecoveryLinkState.State.GREEN, state.state)
    }

    @Test fun exhaustedRedSurvivesAnotherAttemptUntilVerified() {
        begin(TorqueRecoveryPolicy.Step.RESTART_TORQUE)
        state.restartRequested()
        state.exhausted("timeout")
        state.session(true, false)
        state.session(false, true)
        begin(TorqueRecoveryPolicy.Step.REFRESH)
        assertEquals(RecoveryLinkState.State.RED, state.state)
        healthy()
        assertEquals(RecoveryLinkState.State.GREEN, state.state)
    }

    @Test fun skippedOrIntermediateStageCannotClaimExhaustion() {
        begin(TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER)
        state.exhausted("lock_refused")
        assertEquals(RecoveryLinkState.State.AMBER, state.state)
        begin(TorqueRecoveryPolicy.Step.RESTART_TORQUE)
        state.exhausted("cancelled")
        assertEquals(RecoveryLinkState.State.AMBER, state.state)
    }

    @Test fun interruptedDeliveryMustEarnFullTenSecondsAgain() {
        begin()
        assertFalse(state.delivery(1000L, true))
        state.interrupted()
        assertFalse(state.delivery(11000L, true))
        assertFalse(state.delivery(20999L, true))
        assertTrue(state.delivery(21000L, true))
    }

    @Test fun newRecoveryReplacesGreenAndGenericFaultDoesNotClearLatch() {
        begin()
        healthy()
        assertEquals(RecoveryLinkState.State.AMBER, state.visible(true, false))
        assertEquals(RecoveryLinkState.State.GREEN, state.visible(false, false))
        begin(TorqueRecoveryPolicy.Step.REBIND)
        assertEquals(RecoveryLinkState.State.AMBER, state.state)
        state.acknowledge()
        assertEquals(RecoveryLinkState.State.AMBER, state.state)
    }
    @Test fun interruptedAmberDoesNotCarryIntoNextVehicleSession() {
        begin(TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER)
        assertTrue(state.session(true, false))
        assertEquals(RecoveryLinkState.State.NONE, state.state)
        assertNull(state.attempt)
        assertFalse(state.session(true, false))
        assertFalse(state.session(false, true))
        assertEquals(RecoveryLinkState.State.NONE, state.visible(false, false))
        assertFalse(state.delivery(20_000L, true))
        begin()
        assertEquals(RecoveryLinkState.State.AMBER, state.visible(false, false))
    }

    @Test fun amberSurvivesTransportOnlyReconnectAndRedSurvivesVehicleSession() {
        begin()
        state.session(false, false)
        state.session(false, true)
        assertEquals(RecoveryLinkState.State.AMBER, state.state)
        begin(TorqueRecoveryPolicy.Step.RESTART_TORQUE)
        state.restartRequested()
        state.exhausted("timeout")
        state.session(true, false)
        state.session(false, true)
        assertEquals(RecoveryLinkState.State.RED, state.visible(false, false))
        healthy()
    }

    @Test fun healthyStreamDoesNotDisplayOldAmberButVerifiedRecoveryIsGreen() {
        begin(TorqueRecoveryPolicy.Step.RESTART_TORQUE)
        state.restartRequested()
        state.observeStream(true)
        assertEquals(RecoveryLinkState.State.NONE, state.visible(false, false))
        assertEquals(RecoveryLinkState.State.AMBER, state.visible(true, false))
        healthy()
        assertEquals(RecoveryLinkState.State.GREEN, state.visible(false, false))
        state.session(true, false)
        assertFalse(state.streamHealthy)
    }

    @Test fun realFailureRemainsVisibleEvenAfterStreamReturnsUntilVerified() {
        begin(TorqueRecoveryPolicy.Step.RESTART_TORQUE)
        state.restartRequested()
        state.observeStream(false)
        assertEquals(RecoveryLinkState.State.AMBER, state.visible(false, false))
        state.exhausted("real_failure")
        state.observeStream(true)
        assertEquals(RecoveryLinkState.State.RED, state.visible(false, false))
        healthy()
        assertEquals(RecoveryLinkState.State.GREEN, state.visible(false, false))
    }

}
