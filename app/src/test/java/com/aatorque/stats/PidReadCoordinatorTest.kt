package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PidReadCoordinatorTest {
    private val coordinator = PidReadCoordinator<String>()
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
            val first = pool.submit<PidReadCoordinator.Access<String>> {
                coordinator.read("rpm", binder, 1, 1, 0, false, 100, { 100L }) {
                    callCount.incrementAndGet()
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    "rpm"
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val duplicate = pool.submit<PidReadCoordinator.Access<String>> {
                coordinator.read("rpm", binder, 1, 1, 0, false, 100, { 100L }) {
                    callCount.incrementAndGet()
                    "duplicate"
                }
            }
            val other = pool.submit<PidReadCoordinator.Access<String>> {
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
        val nullable = PidReadCoordinator<String?>()
        val first = nullable.read("rpm", binder, 1, 1, 0, false, 100, { now }) { null }
        val second = nullable.read("rpm", binder, 1, 1, 0, false, 100, { now }) { "retry" }
        assertTrue(first.acquired)
        assertFalse(second.acquired)
        assertNull(second.value)
    }

    @Test fun supplementalGroupDoesNotRepeatRecentlyReadOrRegularlyOwnedPids() {
        read("rpm")
        val admitted = coordinator.tryGroup(listOf("rpm", "oil", "load"), binder, 1, 1, 0,
            100, { now }, eligible = { it != "load" }) { ids, _ ->
            assertEquals(listOf("oil"), ids)
            mapOf("oil" to "associated")
        }
        assertEquals(1, admitted)
        val shared = read("oil")
        assertFalse(shared.acquired)
        assertEquals("associated", shared.value)
        now += 100
        assertTrue(read("oil").acquired)
    }

    @Test fun busySupplementalBatchNeverBlocksGaugeOrUnrelatedPid() {
        val nullable = PidReadCoordinator<String?>()
        val pool = Executors.newFixedThreadPool(3)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val group = pool.submit<Int> {
                nullable.tryGroup(listOf("rpm", "load"), binder, 1, 1, 0,
                    100, { 100L }, eligible = { true }) { ids, _ ->
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    ids.associateWith { "batch" }
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val gauge = pool.submit<PidReadCoordinator.Access<String?>> {
                nullable.read("rpm", binder, 1, 1, 0, false, 100, { 100L }, onBusy = { null }) {
                    fail("Duplicate physical read"); "duplicate"
                }
            }
            val other = pool.submit<PidReadCoordinator.Access<String?>> {
                nullable.read("oil", binder, 1, 1, 0, false, 100, { 100L }) { "oil" }
            }
            assertNull(gauge.get(2, TimeUnit.SECONDS).value)
            assertEquals("oil", other.get(2, TimeUnit.SECONDS).value)
            release.countDown()
            assertEquals(2, group.get(5, TimeUnit.SECONDS))
            val after = nullable.read("rpm", binder, 1, 1, 0, false, 100, { 101L }) { "duplicate" }
            assertFalse(after.acquired)
            assertEquals("batch", after.value)
            assertTrue(nullable.read("rpm", binder, 1, 1, 1, false, 100, { 102L }) { "new epoch" }.acquired)
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun supplementalBatchSkipsBusyGaugeWithoutWaiting() {
        val pool = Executors.newSingleThreadExecutor()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val gauge = pool.submit<PidReadCoordinator.Access<String>> {
                coordinator.read("rpm", binder, 1, 1, 0, false, 100, { 100L }) {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    "gauge"
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val count = coordinator.tryGroup(listOf("rpm", "oil"), binder, 1, 1, 0,
                100, { 100L }, eligible = { true }) { ids, _ ->
                assertEquals(listOf("oil"), ids)
                mapOf("oil" to "batch")
            }
            assertEquals(1, count)
            release.countDown()
            assertTrue(gauge.get(5, TimeUnit.SECONDS).acquired)
        } finally { release.countDown(); pool.shutdownNow() }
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
