package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GaugePidReadCoordinatorTest {
    private val coordinator = GaugePidReadCoordinator<String>()
    private val binder = Any()
    private var now = 100L
    private var reads = 0
    private fun read(pid: String = "0c,0", source: Any = binder, generation: Long? = 1L,
                     recovery: Long = 0L, period: Long = 100L, connection: Long = 1L,
                     trip: Boolean = false) =
        coordinator.read(pid, source, generation, connection, recovery, trip, period, { now }) {
            "read-${++reads}"
        }

    @Test fun duplicateGaugeSlotsShareOneActualReadAtManualInterval() {
        val first = read()
        assertTrue(first.acquired)
        now += 99
        val second = read()
        assertFalse(second.acquired)
        assertSame(first.value, second.value)
        assertEquals(1, reads)
        now++
        assertTrue(read().acquired)
        assertEquals(2, reads)
    }

    @Test fun distinctPidsAndChangedManualIntervalAreNotThrottledByOtherPids() {
        assertTrue(read().acquired)
        assertTrue(read("221c1b,-318725782").acquired)
        now += 75
        assertTrue(read(period = 75).acquired)
        assertFalse(read("221c1b,-318725782").acquired)
        assertEquals(3, reads)
    }

    @Test fun oldBindingConnectionSessionRecoveryAndTripResultsCannotBeReused() {
        assertTrue(read().acquired)
        assertTrue(read(generation = 2L).acquired)
        assertTrue(read(generation = 2L, recovery = 1L).acquired)
        assertTrue(read(generation = 2L, recovery = 1L, connection = 2L).acquired)
        val rebound = Any()
        assertTrue(read(source = rebound, generation = 2L, recovery = 1L, connection = 2L).acquired)
        assertTrue(read(source = rebound, generation = 2L, recovery = 1L, connection = 2L, trip = true).acquired)
        assertFalse(read(source = rebound, generation = 2L, recovery = 1L, connection = 2L, trip = true).acquired)
        assertEquals(6, reads)
    }

    @Test fun removingLastDemandDropsCachedResultButRetainingAnotherPidDoesNot() {
        read()
        read("0d,0")
        coordinator.retain(setOf("0d,0"))
        assertTrue(read().acquired)
        assertFalse(read("0d,0").acquired)
    }

    @Test fun concurrentSamePidSharesReadWhileDifferentPidCanProceed() {
        val pool = Executors.newFixedThreadPool(3)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val callCount = AtomicInteger()
        try {
            val first = pool.submit<GaugePidReadCoordinator.Access<String>> {
                coordinator.read("rpm", binder, 1, 1, 0, false, 100, { 100L }) {
                    callCount.incrementAndGet()
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    "rpm"
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val duplicate = pool.submit<GaugePidReadCoordinator.Access<String>> {
                coordinator.read("rpm", binder, 1, 1, 0, false, 100, { 100L }) {
                    callCount.incrementAndGet()
                    "duplicate"
                }
            }
            val other = pool.submit<GaugePidReadCoordinator.Access<String>> {
                coordinator.read("oil", binder, 1, 1, 0, false, 100, { 100L }) { "oil" }
            }
            assertEquals("oil", other.get(5, TimeUnit.SECONDS).value)
            release.countDown()
            assertTrue(first.get(5, TimeUnit.SECONDS).acquired)
            assertFalse(duplicate.get(5, TimeUnit.SECONDS).acquired)
            assertEquals(1, callCount.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun missingObservationIsSharedWithoutRetryStorm() {
        val nullable = GaugePidReadCoordinator<String?>()
        val first = nullable.read("rpm", binder, 1, 1, 0, false, 100, { now }) { null }
        val second = nullable.read("rpm", binder, 1, 1, 0, false, 100, { now }) { "retry" }
        assertTrue(first.acquired)
        assertFalse(second.acquired)
        assertNull(second.value)
    }

    @Test fun dailyPeaksAndModifierCursorsEachSeeSameDistinctTokenExactlyOnce() {
        val first = GaugePidCursor()
        val second = GaugePidCursor()
        val observation = PidValidator.Result(PidValidator.Quality.VALID, 123L)
        assertEquals(PidValidator.Quality.VALID, first.consume(observation, 1).quality)
        assertEquals(PidValidator.Quality.VALID, second.consume(observation, 1).quality)
        assertEquals(PidValidator.Quality.STALE, first.consume(observation, 1).quality)
        assertEquals(PidValidator.Quality.STALE, second.consume(observation, 1).quality)
        val invalid = PidValidator.Result(PidValidator.Quality.SUSPECT, 0L, true)
        assertSame(invalid, first.consume(invalid, 1))
        assertEquals(PidValidator.Quality.STALE, first.consume(observation, 1).quality)
        assertEquals(PidValidator.Quality.VALID, first.consume(observation, 2).quality)
    }
}
