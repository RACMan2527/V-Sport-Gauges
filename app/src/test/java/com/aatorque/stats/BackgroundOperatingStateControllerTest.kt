package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundOperatingStateControllerTest {
    private val disconnected = BackgroundOperatingStateController.State.DISCONNECTED
    private val restricted = BackgroundOperatingStateController.State.RESTRICTED
    private val full = BackgroundOperatingStateController.State.FULL

    @Test fun ecuConnectionWithoutRunningEvidenceRemainsRestricted() {
        val controller = BackgroundOperatingStateController()
        assertEquals(disconnected, controller.update(false, EngineState.State.RUNNING))
        assertEquals(restricted, controller.update(true, EngineState.State.UNKNOWN))
        assertEquals(restricted, controller.update(true, EngineState.State.OFF))
    }

    @Test fun validatedRunningEnablesFullOperationAndStaleRpmDoesNotEndIt() {
        val controller = BackgroundOperatingStateController()
        assertEquals(restricted, controller.update(true, EngineState.State.UNKNOWN))
        assertEquals(full, controller.update(true, EngineState.State.RUNNING))
        repeat(3) { assertEquals(full, controller.update(true, EngineState.State.UNKNOWN)) }
        assertEquals(full, controller.update(true, EngineState.State.RUNNING))
    }

    @Test fun confirmedOffReturnsToRestrictedAndRequiresNewRunningEvidence() {
        val controller = BackgroundOperatingStateController()
        controller.update(true, EngineState.State.RUNNING)
        assertEquals(restricted, controller.update(true, EngineState.State.OFF))
        assertEquals(restricted, controller.update(true, EngineState.State.UNKNOWN))
        assertEquals(full, controller.update(true, EngineState.State.RUNNING))
    }

    @Test fun disconnectClearsFullEligibility() {
        val controller = BackgroundOperatingStateController()
        controller.update(true, EngineState.State.RUNNING)
        assertEquals(disconnected, controller.update(false, EngineState.State.RUNNING))
        assertEquals(restricted, controller.update(true, EngineState.State.UNKNOWN))
    }
}
