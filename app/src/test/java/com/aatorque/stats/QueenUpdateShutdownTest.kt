package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class QueenUpdateShutdownTest {
    @Test fun onlyIdleTorqueDefaultRestartsAfterQueen() {
        for (torque in listOf(true, false))
            for (trial in listOf(true, false))
                for (simulation in listOf(true, false))
                    assertEquals(torque && !trial && !simulation,
                        QueenPostInstallPolicy.restartAllowed(torque, trial, simulation))
    }
}
