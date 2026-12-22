package com.aatorque.stats

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The watchdog logs transitions through DiagnosticLog, which uses Android SystemClock.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PidAvailabilityTest {
    private val distance = "ff1204,0"
    private val rpm = CorePidInventory.RPM
    private val wall = 1_800_000_000_000L

    @Before fun reset() = PidAvailability.clear()
    @After fun cleanup() = PidAvailability.clear()

    @Test fun stationaryRepeatedDistanceDoesNotBecomeUnavailable() {
        for (now in 0L..300_000L step 2000L) {
            val valid = TripSnapshot.validResponse(17.0, wall, TripSnapshot.maximum(distance),
                wall + now, 17.0, wall)
            assertTrue(valid)
            PidAvailability.observe(distance, wall, valid, now)
            assertTrue(PidAvailability.missing(setOf(distance), now, wall + now).isEmpty())
        }
    }

    @Test fun noRecentResponseOrInvalidValueRemainsMissing() {
        PidAvailability.observe(distance, wall, true, 0L)
        assertTrue(distance in PidAvailability.missing(setOf(distance), 15_001L, wall + 15_001L))
        PidAvailability.observe(distance, wall, false, 16_000L)
        assertTrue(distance in PidAvailability.missing(setOf(distance), 16_000L, wall + 16_000L))
        PidAvailability.observe(distance, wall + 18_000L, true, 17_000L)
        assertTrue(distance in PidAvailability.missing(setOf(distance), 17_000L, wall + 17_000L))
    }

    @Test fun staleCorePidStillFailsFreshnessFallback() {
        PidAvailability.observe(rpm, wall, true, 0L)
        PidAvailability.observe(rpm, wall, true, 6_000L)
        assertTrue(rpm in PidAvailability.missing(setOf(rpm), 6_000L, wall + 6_000L))
        PidAvailability.observe(rpm, wall + 6_000L, true, 6_000L)
        assertTrue(PidAvailability.missing(setOf(rpm), 6_000L, wall + 6_000L).isEmpty())
    }

    @Test fun parkedCacheDoesNotTriggerWatchdogButMissingResponsesDo() {
        val watchdog = PidAvailabilityWatchdog()
        val recoveries = mutableListOf<Set<String>>()
        val required = setOf(distance)
        fun update(now: Long) = watchdog.update(now, true, false, required,
            { _, missing -> recoveries.add(missing) },
            observedMissing = PidAvailability.missing(required, now, wall + now))
        for (now in 0L..300_000L step 2000L) {
            PidAvailability.observe(distance, wall, true, now)
            update(now)
        }
        assertTrue(recoveries.isEmpty())
        for (now in 302_000L..350_000L step 2000L) update(now)
        assertEquals(listOf(required), recoveries)
    }
    @Test fun recoveryDetectsPreviouslyAdvancingCustomPidWithoutChangingCachedValidity() {
        val gm = "221154,0"
        PidAvailability.observe(gm, wall, true, 0L)
        PidAvailability.observe(gm, wall + 1_000L, true, 1_000L)
        PidAvailability.observe(gm, wall + 1_000L, true, 32_000L)
        PidAvailability.observe(distance, wall, true, 32_000L)
        assertEquals(setOf(gm), PidAvailability.stalledCustom(setOf(gm, distance), 32_000L, wall + 32_000L))
        assertTrue(PidAvailability.missing(setOf(gm, distance), 32_000L, wall + 32_000L).isEmpty())
        PidAvailability.observe(gm, wall + 32_000L, true, 32_000L)
        assertTrue(PidAvailability.stalledCustom(setOf(gm), 32_000L, wall + 32_000L).isEmpty())
    }
    @Test fun priorWorkingCustomRemainsEligibleAcrossRealReconnect() {
        val gm = "221154,0"
        PidAvailability.observe(gm, wall, true, 0L)
        PidAvailability.observe(gm, wall + 1_000L, true, 1_000L)
        PidAvailability.clearConnection()
        PidAvailability.observe(gm, 0L, false, 50_000L)
        assertEquals(setOf(gm), PidAvailability.stalledCustom(setOf(gm), 50_000L, wall + 50_000L))
    }
    @Test fun noLearnedCustomSourceNeverTriggersHardRecovery() {
        val gm = "221154,0"
        PidAvailability.observe(gm, 0L, false, 0L)
        PidAvailability.observe(gm, 0L, false, 40_000L)
        assertTrue(PidAvailability.stalledCustom(setOf(gm), 40_000L, wall + 40_000L).isEmpty())
    }
    @Test fun signedCustomIdsAndCalculatedSensorsAreLearned() {
        val ids = setOf("221c1b,-318725782", "e15b07,-2138499810")
        for (pid in ids) {
            PidAvailability.observe(pid, wall, true, 0L)
            PidAvailability.observe(pid, wall+1000, true, 1000L)
        }
        assertEquals(ids, PidAvailability.learnedCustom())
        PidAvailability.clearConnection()
        assertEquals(ids, PidAvailability.stalledCustom(ids, 40_000L, wall+40_000L))
    }

    @Test fun recoveryVerificationRequiresActualTargetSamplesAndAdvancingCoreToken() {
        PidAvailability.observe(rpm, wall, true, 0L)
        PidAvailability.observe(distance, wall, true, 0L)
        val baseline = PidAvailability.recoveryBaseline(setOf(rpm, distance))
        assertEquals(setOf(rpm, distance), PidAvailability.recoveryPending(baseline, 1000L, 1000L, wall+1000))
        PidAvailability.observe(rpm, wall, true, 1000L)
        PidAvailability.observe(distance, wall, true, 1000L)
        assertEquals(setOf(rpm), PidAvailability.recoveryPending(baseline, 1000L, 1000L, wall+1000))
        PidAvailability.observe(rpm, wall+2000, true, 2000L)
        assertTrue(PidAvailability.recoveryPending(baseline, 1000L, 2000L, wall+2000).isEmpty())
        PidAvailability.clearConnection()
        assertEquals(setOf(rpm, distance), PidAvailability.recoveryPending(baseline, 1000L, 3000L, wall+3000))
    }

    @Test fun unchangedTimestampCannotAuthenticateChangedDistance() {
        assertFalse(TripSnapshot.validResponse(17.1, wall, TripSnapshot.maximum(distance),
            wall + 60_000L, 17.0, wall))
        assertFalse(TripSnapshot.validResponse(Double.NaN, wall, TripSnapshot.maximum(distance),
            wall + 60_000L, 17.0, wall))
    }

    @Test fun restoredCoreReadinessVerifiesRecoveryWithoutSeparateAvailabilityLedger() {
        val ids = CorePidInventory.ids
        val generation = PidSampleCache.beginSession()
        try {
            val baseline = PidAvailability.recoveryBaseline(ids, emptyMap())
            assertEquals(ids, PidAvailability.recoveryPending(baseline, 1000L, 1000L, wall+1000,
                emptyMap(), wall))
            for (pid in ids) {
                val value = if (pid == rpm) 700.0 else 0.0
                PidSampleCache.publish(generation, pid, value, wall+2000, PidValidator.Quality.VALID, 2000L, wall+2000)
            }
            val snapshot = PidSampleCache.coreSnapshot(generation).latest
            assertTrue(PidAvailability.recoveryBaseline(ids).values.all { it == null })
            assertTrue(PidAvailability.recoveryPending(baseline, 1000L, 2000L, wall+2000, snapshot, wall).isEmpty())
            assertTrue(PidAvailability.recoveryEvidence(ids, 2000L, snapshot).contains("core_token="))
            assertEquals(ids, PidAvailability.recoveryPending(baseline, 1000L, 5000L, wall+5000, snapshot, wall))
            assertEquals(ids, PidAvailability.recoveryPending(baseline, 1000L, 2000L, wall+2000, snapshot, wall+2001))
            val repeated = PidAvailability.recoveryBaseline(ids, snapshot)
            assertEquals(ids, PidAvailability.recoveryPending(repeated, 2000L, 2000L, wall+2000, snapshot, wall))
            PidSampleCache.publish(generation, rpm, null, wall+2100, PidValidator.Quality.SUSPECT, 2100L, wall+2100)
            assertEquals(setOf(rpm), PidAvailability.recoveryPending(baseline, 1000L, 2100L, wall+2100,
                PidSampleCache.coreSnapshot(generation).latest, wall))
        } finally { PidSampleCache.endSession(generation) }
    }

}
