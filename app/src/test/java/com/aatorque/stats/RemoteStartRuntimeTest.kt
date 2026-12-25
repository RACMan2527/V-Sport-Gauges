package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RemoteStartRuntimeTest {
    private val epoch = 1_797_000_000_000L
    @Test fun confirmsDelayedRpmAndEstimatesGap() {
        val r = RemoteStartFuelEstimate.fromRuntime(epoch, epoch, epoch+60_000, epoch+59_000,
            true, true, true, true, 0.001)
        assertNotNull(r)
        assertEquals(60_000L, r!!.durationMs)
        assertEquals(0.014, r.gallons, 0.000001)
    }
    @Test fun rejectsOrdinaryStartMotionAndInvalidWindows() {
        fun result(start: Long, fuel: Long, rpm: Long, stationary: Boolean) =
            RemoteStartFuelEstimate.fromRuntime(start, epoch, fuel, rpm, true, true, true, stationary, null)
        assertNull(result(epoch, epoch+3_000, epoch+2_000, true))
        assertNull(result(epoch, epoch+60_000, epoch+59_000, false))
        assertNull(result(epoch-901_000, epoch+1_000, epoch+1_000, true))
        assertNull(result(epoch+20_000, epoch+60_000, epoch+59_000, true))
    }
    @Test fun increasingRuntimeCanConfirmWhileRpmUnknown() {
        assertNotNull(RemoteStartFuelEstimate.fromRuntime(epoch, epoch, epoch+60_000, 0,
            true, false, true, true, null))
        assertNull(RemoteStartFuelEstimate.fromRuntime(epoch, epoch, epoch+60_000, 0,
            true, false, false, true, null))
    }

    @Test fun singleRuntimeReadingCannotQualifyEvenWithRunningRpm() {
        assertNull(RemoteStartFuelEstimate.fromRuntime(epoch - 60_000, epoch, epoch + 2_000,
            epoch + 2_000, true, true, false, true, null))
    }

    @Test fun actualDec24MorningStartAfterUnconfirmedShutdown() {
        val prior = EngineSessionHistory.Checkpoint(1798054431319L, 1798054325501L)
        val connection = 1798128336111L
        val first = EngineRuntimeEvidence.Reading(connection, 74, 1798128342868L, 0, 0, false)
        val second = EngineRuntimeEvidence.Reading(connection, 79, 1798128347741L, 0, 0, true)
        assertTrue(EngineRuntimeEvidence.increasing(first, second.seconds, second.token))
        assertTrue(prior.canCompensate(connection, 0, second.startWall, 0))
        val result = RemoteStartFuelEstimate.fromRuntime(second.startWall, connection,
            1798128339447L, 1798128340392L, true, true, true, true, null)!!
        assertEquals(70_706L, result.durationMs)
        assertEquals(0.01649806666666667, result.gallons, 1e-9)
    }

    @Test fun actualDec24EveningRetainsStationaryFuelEndpointThroughDrivingAndUpgrade() {
        val previousRunning = 1798135669811L
        val prior = EngineSessionHistory.Checkpoint(previousRunning, 1798054325501L, 1798128268741L)
        val connection = 1798153584849L
        val fuelToken = 1798153766334L
        val first = EngineRuntimeEvidence.Reading(connection, 268, 1798153767385L, 0, 3444, false)
        val second = EngineRuntimeEvidence.Reading(connection, 273, 1798153772729L, 0, 3179, true)
        assertTrue(EngineRuntimeEvidence.increasing(first, second.seconds, second.token))
        val motion = RemoteStartStartupMotion()
        motion.observe(stationary = false, moving = false, firstFuel = false) // UNKNOWN
        motion.observe(stationary = true, moving = false, firstFuel = true)
        motion.observe(stationary = false, moving = true, firstFuel = false)
        assertTrue(motion.stationaryAtFuel)
        assertTrue(prior.canCompensate(connection, 0, second.startWall, 0))
        val result = RemoteStartFuelEstimate.fromRuntime(second.startWall, connection, fuelToken,
            1798153768495L, true, true, second.increasing, motion.stationaryAtFuel, 0.000326983)!!
        assertEquals(266_605L, result.durationMs)
        assertEquals(0.06220783333333334, result.gallons, 1e-9)
        // Same physical session, new ECU epoch after Queen Installer.
        val reconnect = 1798153836046L
        val afterUpgrade = EngineSessionHistory.Checkpoint(1798153827072L, prior.stoppedAt, second.startWall)
        assertFalse(afterUpgrade.canCompensate(reconnect, 0, 1798153499002L, second.startWall))
    }

    @Test fun movementBeforeFuelOrUnknownAtFuelCannotQualify() {
        val motion = RemoteStartStartupMotion()
        motion.observe(stationary = false, moving = true, firstFuel = false)
        motion.observe(stationary = true, moving = false, firstFuel = true)
        assertFalse(motion.stationaryAtFuel)
        motion.reset()
        motion.observe(stationary = false, moving = false, firstFuel = true)
        motion.observe(stationary = true, moving = false, firstFuel = false)
        assertFalse(motion.stationaryAtFuel)
        motion.reset()
        motion.observe(stationary = true, moving = false, firstFuel = true)
        assertTrue(motion.stationaryAtFuel)
    }
}
