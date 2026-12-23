package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class TorqueTransportCircuitTest {
    @Test fun repeatedFieldCadenceTripsAndBlocksExtraRebinds() {
        val guard = TorqueDisconnectGuard()
        assertFalse(guard.disconnected(0))
        assertFalse(guard.disconnected(28699))
        assertTrue(guard.disconnected(57612))
        assertTrue(guard.tripped)
        for (now in listOf(86000L, 115000L, 144000L, 177000L)) {
            guard.disconnected(now)
            assertFalse(guard.allowRetry(now))
        }
        assertTrue(guard.allowRetry(177612))
        assertFalse(guard.allowRetry(177613))
        assertTrue(guard.allowRetry(297612))
    }

    @Test fun briefReconnectsDoNotClearCircuitButSustainedFreshDeliveryDoes() {
        val guard = TorqueDisconnectGuard()
        guard.disconnected(0); guard.disconnected(29000); guard.disconnected(58000)
        assertFalse(guard.observe(63000, true))
        assertFalse(guard.observe(71000, false))
        assertFalse(guard.observe(92000, true))
        assertFalse(guard.observe(151999, true))
        assertTrue(guard.observe(152000, true))
        assertFalse(guard.tripped)
        assertTrue(guard.allowRetry(152001))
    }

    @Test fun sporadicLossesOrNewConfirmedVehicleSessionDoNotTrip() {
        val guard = TorqueDisconnectGuard()
        guard.disconnected(0)
        guard.disconnected(121000)
        assertFalse(guard.disconnected(150000))
        guard.reset()
        assertFalse(guard.disconnected(160000))
        assertFalse(guard.tripped)
    }
}
