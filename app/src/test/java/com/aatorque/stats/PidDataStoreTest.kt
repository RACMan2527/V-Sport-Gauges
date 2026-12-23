package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PidDataStoreTest {
    private val data = PidDataManager().data
    private val rpm = CorePidInventory.RPM
    private val wall = 1_800_000_000_000L
    private var session = data.beginSession(0L, wall)
    private fun valid(at: Long, token: Long, value: Double = 700.0, strict: Boolean = true): Boolean =
        data.publish(session, rpm, at, at, wall + at, PidDataStore.Outcome.VALID, value, token,
            requireStableValueForToken = strict)

    @Test fun repeatedTokensRemainValidAndDoNotAllocateAnotherSampleOrCountAsSourceUpdate() {
        assertTrue(valid(100L, wall + 50))
        val first = data.currentReading(session, rpm)!!
        assertTrue(valid(200L, wall + 50))
        assertSame(first, data.currentReading(session, rpm))
        assertEquals(150L, first.sourceAgeMs(200L))
        assertEquals(PidDataStore.Outcome.VALID, data.state(session, rpm)?.outcome)
        assertEquals(200L, data.state(session, rpm)?.lastResponseAtMs)
        assertEquals(1L, data.catalogSnapshot().getValue(rpm).sourceObservations)
        assertTrue(valid(500L, wall + 450)) // numerical RPM is unchanged
        val summary = data.catalogSnapshot().getValue(rpm)
        assertEquals(2L, summary.sourceObservations)
        assertEquals(400.0, summary.meanSourceIntervalMs!!, 0.0)
    }

    @Test fun oldSessionCallbacksAndCachedPreSessionValuesCannotBecomeCurrentEvidence() {
        assertTrue(valid(50L, wall + 20))
        val old = session
        session = data.beginSession(100L, wall + 100)
        assertNull(data.state(session, rpm))
        assertFalse(data.publish(old, rpm, 200L, 200L, wall + 200,
            PidDataStore.Outcome.VALID, 750.0, wall + 150))
        assertTrue(valid(200L, wall + 50))
        assertNull(data.currentReading(session, rpm))
        assertFalse(data.state(session, rpm)!!.lastUsable!!.currentSessionEvidence)
        assertTrue(valid(300L, wall + 250))
        assertNotNull(data.currentReading(session, rpm))
        data.endSession(old)
        assertNotNull(data.currentReading(session, rpm))
        data.endSession(session)
        assertNull(data.currentReading(session, rpm))
        assertEquals(2L, data.catalogSnapshot().getValue(rpm).sourceObservations)
        assertNull(data.catalogSnapshot().getValue(rpm).meanSourceIntervalMs)
    }

    @Test fun opaqueTokensNeedAnObservedTransitionAndDoNotInventSourceAge() {
        assertTrue(valid(100L, 10L))
        assertNull(data.currentReading(session, rpm))
        assertTrue(valid(200L, 10L))
        assertNull(data.currentReading(session, rpm))
        assertTrue(valid(300L, 11L))
        val r = data.currentReading(session, rpm)!!
        assertNull(r.sourceAgeMs(450))
        assertEquals(150L, r.tokenHeldForMs(450))
        assertNull(data.catalogSnapshot().getValue(rpm).meanSourceIntervalMs)
    }

    @Test fun failureIsDistinctFromHeldValueAndRecordedOncePerIncident() {
        valid(100L, wall + 80)
        val good = data.currentReading(session, rpm)
        for (at in listOf(200L, 300L)) {
            assertTrue(data.publish(session, rpm, at, at, wall + at, PidDataStore.Outcome.UNRESPONSIVE))
        }
        val failed = data.state(session, rpm)!!
        assertSame(good, failed.lastUsable)
        assertNull(failed.currentReading)
        assertNull(data.currentReading(session, rpm))
        assertEquals(100L, failed.lastResponseAtMs)
        assertEquals(1L, data.catalogSnapshot().getValue(rpm).unresponsiveIncidents)
        assertTrue(valid(400L, wall + 350))
        assertNotNull(data.currentReading(session, rpm))
        assertNull(data.catalogSnapshot().getValue(rpm).meanSourceIntervalMs)
    }

    @Test fun sentinelFutureAndRegressedTokensAndStrictConflictsCannotReplaceUsableData() {
        valid(100L, wall + 90)
        val original = data.currentReading(session, rpm)
        assertTrue(valid(200L, wall + 90, 800.0))
        assertEquals("conflicting_source_value", data.state(session, rpm)?.reason)
        assertTrue(valid(300L, wall + 50))
        assertEquals("source_timestamp_regressed", data.state(session, rpm)?.reason)
        assertTrue(valid(400L, wall + 500))
        assertEquals("future_source_timestamp", data.state(session, rpm)?.reason)
        assertTrue(valid(500L, wall + 450, Float.MAX_VALUE.toDouble()))
        assertEquals("invalid_value", data.state(session, rpm)?.reason)
        assertSame(original, data.state(session, rpm)?.lastUsable)
        assertFalse(valid(50L, wall + 40))
        assertEquals(1L, data.catalogSnapshot().getValue(rpm).invalidIncidents)
    }

    @Test fun derivedValuesCanChangeWithSameTokenWithoutPretendingSourceUpdated() {
        valid(100L, wall + 90, 120.0, false)
        valid(200L, wall + 90, 125.0, false)
        val reading = data.currentReading(session, rpm)!!
        assertEquals(125.0, reading.value, 0.0)
        assertEquals(110L, reading.sourceAgeMs(200L))
        assertEquals(1L, data.catalogSnapshot().getValue(rpm).sourceObservations)
    }

    @Test fun coherentSnapshotIsIndependentOfLaterPublication() {
        valid(100L, wall + 90)
        val oil = "221c1b,-318725782"
        data.publish(session, oil, 100, 100, wall + 100, PidDataStore.Outcome.VALID, 43.0, wall + 80)
        val snapshot = data.snapshot(session, listOf(rpm, oil))
        valid(200L, wall + 190, 900.0)
        assertEquals(700.0, snapshot.getValue(rpm).currentReading!!.value, 0.0)
        assertEquals(43.0, snapshot.getValue(oil).currentReading!!.value, 0.0)
        assertEquals(900.0, data.currentReading(session, rpm)!!.value, 0.0)
    }
    @Test fun ordinaryGaugeReconcilesCanonicalRejectionWithoutRejectingValidRepeatedTokens() {
        val pid = "05,0" // not a core/APL PID
        fun observe(at: Long, token: Long, quality: PidValidator.Result): PidValidator.Result? =
            data.publishOutcome(session, pid, at, at, wall + at, PidDataStore.Outcome.VALID,
                90.0, token)?.let { canonicalGaugeQuality(quality, it) }
        val validQuality = PidValidator.Result(PidValidator.Quality.VALID, wall + 90)
        val cachedQuality = PidValidator.Result(PidValidator.Quality.STALE, wall + 90)
        assertSame(validQuality, observe(100L, wall + 90, validQuality))
        assertSame(cachedQuality, observe(200L, wall + 90, cachedQuality))
        val regressed = observe(300L, wall + 50,
            PidValidator.Result(PidValidator.Quality.VALID, wall + 50))!!
        assertEquals(PidValidator.Quality.SUSPECT, regressed.quality)
        assertEquals(PidDataStore.Outcome.INVALID, data.state(session, pid)?.outcome)
        assertEquals("source_timestamp_regressed", data.state(session, pid)?.reason)
        assertNull(data.currentReading(session, pid))
        assertNull(observe(250L, wall + 200, validQuality))
        val restored = PidValidator.Result(PidValidator.Quality.VALID, wall + 350)
        assertSame(restored, observe(400L, wall + 350, restored))
        val future = observe(500L, wall + 600,
            PidValidator.Result(PidValidator.Quality.VALID, wall + 600))!!
        assertEquals(PidValidator.Quality.SUSPECT, future.quality)
        assertEquals("future_source_timestamp", data.state(session, pid)?.reason)
    }
}
