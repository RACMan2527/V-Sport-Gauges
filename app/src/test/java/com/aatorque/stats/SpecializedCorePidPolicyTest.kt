package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SpecializedCorePidPolicyTest {
    private val wall = 1_800_000_000_000L
    private val rpm = CorePidInventory.RPM

    @Test fun minimumRequiresRunningRpmAndSourceNoOlderThanTwoSeconds() {
        assertTrue(SpecializedCorePidPolicy.runningRpm(301.0, wall - 2000, wall))
        assertTrue(SpecializedCorePidPolicy.runningRpm(7000.0, wall, wall))
        for (value in listOf(null, 0.0, 300.0, 7001.0, Double.NaN, Float.MAX_VALUE.toDouble()))
            assertFalse(SpecializedCorePidPolicy.runningRpm(value, wall, wall))
        for (token in listOf(0L, wall - 2001L, wall + 1L))
            assertFalse(SpecializedCorePidPolicy.runningRpm(700.0, token, wall))
    }

    @Test fun finalMinimumRequiresBothDifferentValueAndDifferentTimestamp() {
        val original = wall - 1000
        assertFalse(SpecializedCorePidPolicy.runningRpm(700.0, wall, wall, 700.0, original))
        assertFalse(SpecializedCorePidPolicy.runningRpm(800.0, original, wall, 700.0, original))
        assertTrue(SpecializedCorePidPolicy.runningRpm(800.0, wall, wall, 700.0, original))
    }

    @Test fun speedUsesOriginalUnitsZeroAndCurrentSessionBounds() {
        val connection = wall - 1000
        assertEquals(0.0, SpecializedCorePidPolicy.speedMph(0.0, wall, "km/h", connection, wall)!!, 0.0)
        assertEquals(100.0 / 1.609344, SpecializedCorePidPolicy.speedMph(100.0, wall, "kph", connection, wall)!!, 0.00001)
        assertEquals(55.0, SpecializedCorePidPolicy.speedMph(55.0, wall, "MPH", connection, wall)!!, 0.0)
        assertNull(SpecializedCorePidPolicy.speedMph(55.0, wall, "unknown", connection, wall))
        assertNull(SpecializedCorePidPolicy.speedMph(-1.0, wall, "mph", connection, wall))
        assertNull(SpecializedCorePidPolicy.speedMph(256.0, wall, "mph", connection, wall))
        assertNull(SpecializedCorePidPolicy.speedMph(55.0, wall - 1001, "mph", connection, wall))
        assertNull(SpecializedCorePidPolicy.speedMph(55.0, wall - 2001, "mph", wall - 3000, wall))
    }

    @Test fun repeatedSourceTokenCanBeReusedWithoutAnotherRead() {
        val store = PidDataStore()
        val session = store.beginSession(0L, wall)
        store.publish(session, rpm, 10L, 10L, wall + 10L, PidDataStore.Outcome.VALID, 750.0, wall + 5L)
        val first = store.currentReading(session, rpm)!!
        store.publish(session, rpm, 100L, 100L, wall + 100L, PidDataStore.Outcome.VALID, 750.0, wall + 5L)
        assertSame(first, SpecializedCorePidPolicy.reusable(store.state(session, rpm), 150L, wall + 150L, 100L, Long.MIN_VALUE))
        assertNull(SpecializedCorePidPolicy.reusable(store.state(session, rpm), 201L, wall + 201L, 100L, Long.MIN_VALUE))
        assertNull(SpecializedCorePidPolicy.reusable(store.state(session, rpm), 150L, wall + 2010L, 100L, Long.MIN_VALUE))
    }

    @Test fun invalidRetiredOrPreRecoveryObservationsCannotSatisfySpecializedDemand() {
        val store = PidDataStore()
        val session = store.beginSession(0L, wall)
        store.publish(session, rpm, 100L, 100L, wall + 100L, PidDataStore.Outcome.VALID, 750.0, wall + 50L)
        assertNull(SpecializedCorePidPolicy.reusable(store.state(session, rpm), 120L, wall + 120L, 100L, 110L))
        assertNotNull(SpecializedCorePidPolicy.reusable(store.state(session, rpm), 120L, wall + 120L, 100L, 99L))
        store.publish(session, rpm, 130L, 130L, wall + 130L, PidDataStore.Outcome.INVALID)
        assertNotNull(store.state(session, rpm)?.lastUsable)
        assertNull(SpecializedCorePidPolicy.reusable(store.state(session, rpm), 140L, wall + 140L, 100L, 99L))
        store.endSession(session)
        assertNull(SpecializedCorePidPolicy.reusable(store.state(session, rpm), 150L, wall + 150L, 100L, Long.MIN_VALUE))
    }

    @Test fun minimumCannotSpanConnectionRecoveryOrSessionChange() {
        val initial = SpecializedCoreReading(700.0, wall, true, generation = 1L,
            connectionEpoch = wall, recoveryEpoch = 1L)
        assertTrue(initial.sameSessionAs(initial.copy(value = 800.0, sourceToken = wall + 5000L)))
        assertFalse(initial.sameSessionAs(initial.copy(generation = 2L)))
        assertFalse(initial.sameSessionAs(initial.copy(connectionEpoch = wall + 1L)))
        assertFalse(initial.sameSessionAs(initial.copy(recoveryEpoch = 2L)))
    }

    @Test fun gaugeProcessingDoesNotIssuePhysicalPidReads() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val source = root.resolve("com/aatorque/stats/TorqueRefresher.kt").readText()
        assertFalse(source.contains("AcquisitionDiagnostics.read("))
        assertFalse(source.contains("TorquePidSource.read"))
        assertFalse(source.contains("PidSampleCache.request("))
        assertTrue(source.contains("SpecializedCoreRequest.RPM_MINIMUM"))
        assertTrue(source.contains("SpecializedCoreRequest.LIMIT_DELTA"))
    }
}
