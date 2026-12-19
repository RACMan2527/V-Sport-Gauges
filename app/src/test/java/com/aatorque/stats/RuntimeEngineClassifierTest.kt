package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RuntimeEngineClassifierTest {
    private val epoch = 1_797_000_000_000L
    private fun reading(seconds: Long, token: Long) =
        EngineRuntimeEvidence.Reading(epoch, seconds, token, 0L, 0L, false)

    @Test fun frozenCounterWithLiveEcuMeansAcc() {
        assertEquals(RuntimeEngineClassifier.Mode.OFF_ACC,
            RuntimeEngineClassifier.mode(reading(817, epoch + 10000), reading(817, epoch + 13000), true, false))
    }

    @Test fun frozenCounterWithoutEcuCannotProveInactiveEngine() {
        assertEquals(RuntimeEngineClassifier.Mode.UNKNOWN,
            RuntimeEngineClassifier.mode(reading(817, epoch + 10000), reading(817, epoch + 13000), false, false))
    }

    @Test fun advancingRuntimeMeansRunning() {
        assertEquals(RuntimeEngineClassifier.Mode.RUNNING,
            RuntimeEngineClassifier.mode(reading(30, epoch + 10000), reading(33, epoch + 13000), true, false))
    }

    @Test fun oneSecondOrCachedReadingIsUnknown() {
        assertEquals(RuntimeEngineClassifier.Mode.UNKNOWN,
            RuntimeEngineClassifier.mode(reading(817, epoch + 10000), reading(817, epoch + 11000), true, false))
        assertEquals(RuntimeEngineClassifier.Mode.UNKNOWN,
            RuntimeEngineClassifier.mode(reading(817, epoch + 10000), reading(817, epoch + 10000), true, false))
    }

    @Test fun shutdownCandidateRequiresPriorRunningAndNoContradictoryRpm() {
        val off = RuntimeEngineClassifier.Mode.OFF_ACC
        assertTrue(RuntimeEngineClassifier.shutdownCandidate(off, true, false, false))
        assertFalse(RuntimeEngineClassifier.shutdownCandidate(off, false, false, false))
        assertFalse(RuntimeEngineClassifier.shutdownCandidate(off, true, true, false))
        assertFalse(RuntimeEngineClassifier.shutdownCandidate(off, true, false, true))
        assertFalse(RuntimeEngineClassifier.shutdownCandidate(
            RuntimeEngineClassifier.Mode.UNKNOWN, true, false, false))
        assertFalse(RuntimeEngineClassifier.shutdownCandidate(
            RuntimeEngineClassifier.Mode.RUNNING, true, false, false))
    }

    @Test fun sessionIdentityDistinguishesReconnectFromNewStart() {
        val oldStart = epoch - 60_000L
        val prior = EngineSessionHistory.Checkpoint(epoch - 10_000L, epoch - 120_000L, oldStart)
        assertEquals(RuntimeEngineClassifier.Session.SAME, RuntimeEngineClassifier.session(prior, oldStart + 1000L))
        assertEquals(RuntimeEngineClassifier.Session.UNDETERMINED,
            RuntimeEngineClassifier.session(EngineSessionHistory.Checkpoint(), oldStart))
    }
}
