package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class EngineSessionHistoryTest {
    private val started = 1_797_621_579_584L
    private val firstReconnect = 1_797_621_842_236L
    private val upgradeReconnect = 1_797_621_913_339L

    @Test fun unplugReconnectDuringRunningSessionCannotQualifyRemoteStart() {
        val prior = EngineSessionHistory.Checkpoint(started + 60_000L, started - 60_000L, started)
        assertEquals("existing_engine_session", prior.runtimeReason(started + 2_000L))
        assertFalse(prior.canCompensate(upgradeReconnect, 0L, started + 2_000L, 0L))
    }

    @Test fun persistedRuntimeIdentitySurvivesQueenInstallerRestart() {
        val start = started
        val prior = EngineSessionHistory.Checkpoint(start + 60_000L, start - 120_000L, start)
        assertEquals("existing_engine_session", prior.runtimeReason(start + 1_000L))
        assertFalse(prior.canCompensate(upgradeReconnect, 0L, start + 1_000L, 0L))
    }

    @Test fun genuineNewSessionAfterConfirmedShutdownIsNotConfusedWithOldRuntime() {
        val prior = EngineSessionHistory.Checkpoint(started + 60_000L, started + 120_000L, started)
        assertEquals("new_engine_session", prior.runtimeReason(started + 150_000L))
        assertTrue(prior.canCompensate(upgradeReconnect, 0L, started + 150_000L, 0L))
    }

    @Test fun actualDec18ReconnectAndUpgradeAreSamePhysicalEngineSession() {
        // The 14:19 start was observed well before the two false applications.
        val beforeReconnect = EngineSessionHistory.Checkpoint(started + 30_000, started - 60_000)
        assertEquals("existing_engine_session", beforeReconnect.runtimeReason(1_797_621_579_988L))
        assertFalse(beforeReconnect.canCompensate(firstReconnect, 0, 1_797_621_579_988L, 0))
        val afterRestore = EngineSessionHistory.Checkpoint(firstReconnect + 50_000, started - 60_000)
        assertEquals("existing_engine_session", afterRestore.runtimeReason(1_797_621_580_052L))
        assertFalse(afterRestore.canCompensate(upgradeReconnect, 0, 1_797_621_580_052L, 0))
        assertFalse(afterRestore.canCompensate(upgradeReconnect, 0, 0, 0))
    }

    @Test fun newInstallWithNoHistoryFailsClosed() {
        val p = EngineSessionHistory.Checkpoint()
        assertEquals("no_confirmed_prior_shutdown", p.runtimeReason(started))
        assertFalse(p.canCompensate(firstReconnect, 0, started, 0))
        assertFalse(p.canCompensate(firstReconnect, 0, 0, 0))
    }

    @Test fun actualNewStartAfterConfirmedStopIsEligibleOnlyOnce() {
        val stop = started - 60_000
        val p = EngineSessionHistory.Checkpoint(stop - 10_000, stop)
        assertEquals("new_engine_session", p.runtimeReason(started))
        assertTrue(p.canCompensate(firstReconnect, 0, started, 0))
        assertFalse(p.canCompensate(upgradeReconnect, stop, started + 500, started))
        assertFalse(p.canCompensate(upgradeReconnect, stop, 0, started))
        // Runtime unavailable: prior stop is still required and uniquely consumed.
        assertTrue(p.canCompensate(firstReconnect, 0, 0, 0))
        assertFalse(p.canCompensate(upgradeReconnect, stop, 0, 0))
    }

    @Test fun runtimeBeforeShutdownIsNotNewStart() {
        val p = EngineSessionHistory.Checkpoint(started - 10_000, started + 5_000)
        assertEquals("runtime_predates_shutdown", p.runtimeReason(started))
        assertFalse(p.canCompensate(firstReconnect, 0, started, 0))
    }

    @Test fun aSecondGenuineStartAfterLaterStopIsEligible() {
        val stop = upgradeReconnect + 100_000
        val p = EngineSessionHistory.Checkpoint(upgradeReconnect + 50_000, stop)
        assertTrue(p.canCompensate(stop + 100_000, started - 60_000, stop + 30_000, started))
    }

    @Test fun unconfirmedShutdownRequiresNewPhysicalStartBeyondPreviousRunning() {
        val prior = EngineSessionHistory.Checkpoint(started, started - 100_000, started - 200_000)
        assertFalse(prior.fallbackEligible(firstReconnect))
        assertTrue(prior.canCompensate(firstReconnect, 0, started + 60_000, 0))
        assertFalse(prior.canCompensate(firstReconnect, 0, started + 4_000, 0))
        assertFalse(prior.canCompensate(firstReconnect, 0, 0, 0))
        assertFalse(prior.canCompensate(firstReconnect, 0, firstReconnect + 3_000, 0))
    }

    @Test fun runtimeIdentityCannotBeAccountedTwiceAfterProcessRestart() {
        val prior = EngineSessionHistory.Checkpoint(started, started - 1_000)
        val newStart = started + 60_000
        assertTrue(prior.canCompensate(firstReconnect, 0, newStart, 0))
        assertFalse(prior.canCompensate(upgradeReconnect, 0, newStart + 2_000, newStart))
        // Another new physical start can still be recognized without a confirmed stop.
        val nextPrior = EngineSessionHistory.Checkpoint(newStart + 20_000, started - 1_000, newStart)
        assertTrue(nextPrior.canCompensate(upgradeReconnect, 0, newStart + 100_000, newStart))
    }
}
