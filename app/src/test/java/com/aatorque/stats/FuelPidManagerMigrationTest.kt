package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class FuelPidManagerMigrationTest {
    @Test fun partialBatchNeverAssociatesCountersWithWrongTokens() {
        val values = doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0)
        val tokens = longArrayOf(1, 2, 3, 4, 5)
        val full = FuelPidBatchPolicy.normalize(5, values, tokens)
        assertSame(values, full.first)
        assertSame(tokens, full.second)
        for (partial in listOf(FuelPidBatchPolicy.normalize(5, values.copyOf(4), tokens),
            FuelPidBatchPolicy.normalize(5, values, tokens.copyOf(4)))) {
            assertEquals(5, partial.first.size)
            assertEquals(5, partial.second.size)
            assertTrue(partial.first.all { it.isNaN() })
            assertTrue(partial.second.all { it == 0L })
        }
    }

    @Test fun heldDistanceProjectionNeverChangesRawCanonicalEvidence() {
        val manager = PidDataManager()
        val store = manager.data
        val session = store.beginSession(0L, 1_800_000_000_000L)
        val pid = "ff1204,0"
        val token = session.startedWallMs + 50
        store.publish(session, pid, 50, 60, token + 10, PidDataStore.Outcome.VALID, 12.0, token)
        store.publish(session, pid, 200, 210, token + 160, PidDataStore.Outcome.MISSING)
        val projection = FuelTripProjection()
        val epoch = FuelPidEpoch(Any(), session.generation, 1L, 0L)
        projection.publish(epoch, 220, mapOf(pid to TripSnapshot.Reading(12.0, token)))
        assertEquals(12.0, projection.read(epoch, 230L, pid)!!.value, 0.0)
        assertNull(store.currentReading(session, pid))
        assertEquals(210L, store.state(session, pid)!!.lastObservedAtMs)
        assertEquals(PidDataStore.Outcome.MISSING, store.state(session, pid)!!.outcome)
        assertNull(projection.read(epoch.copy(recovery = 1L), 230L, pid))
        assertNull(projection.read(epoch.copy(generation = session.generation + 1), 230L, pid))
        assertNull(projection.read(epoch.copy(binder = Any()), 230L, pid))
        assertNull(projection.read(epoch.copy(connection = 2L), 230L, pid))
        assertNull(projection.read(epoch, 5221L, pid))
        projection.clear()
        assertNull(projection.read(epoch, 230L, pid))
    }

    @Test fun fuelDemandSharesRPMAndReleasesOnlyItsOwnRequests() {
        val manager = PidDataManager()
        val rpm = CorePidInventory.RPM
        val gauge = manager.subscribe("gauge:dashboard", listOf(rpm))
        val fuel = manager.subscribe("fuel", FuelPidAcquisition.ids)
        assertEquals(7, manager.demandSnapshot().activePidIds.size)
        assertEquals(2, manager.demandSnapshot().subscriberCount(rpm))
        assertTrue(manager.demandSnapshot().activePidIds.contains("2f,0"))
        fuel.close()
        assertEquals(listOf(rpm), manager.demandSnapshot().activePidIds)
        gauge.close()
    }

    @Test fun fuelConsumerCountsDistinctTokensRatherThanRepeatedReads() {
        val cursor = GaugePidCursor()
        val sample = PidValidator.Result(PidValidator.Quality.VALID, 10L)
        assertEquals(PidValidator.Quality.VALID, cursor.consume(sample, 1L).quality)
        assertEquals(PidValidator.Quality.STALE, cursor.consume(sample, 1L).quality)
        assertEquals(PidValidator.Quality.VALID, cursor.consume(sample.copy(updateTime = 11L), 1L).quality)
        assertEquals(PidValidator.Quality.VALID, cursor.consume(sample, 2L).quality)
    }
}
