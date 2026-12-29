package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GaugePidSchedulerTest {
    @Test fun nativePublicationWakesOnlyDemandedRecipientsAndBypassesPolling() {
        val hits = AtomicInteger()
        val pushed = CountDownLatch(1)
        val scheduler = GaugePidScheduler<String>(50L) { pid, targets, _ ->
            hits.incrementAndGet()
            if (pid=="rpm" && targets.size==2) pushed.countDown()
        }
        try {
            scheduler.pushActive = { true }
            scheduler.replace("screen",listOf(request("rpm","dial"),request("rpm","view"),request("speed","speed")))
            scheduler.publish(setOf("rpm","unsubscribed"))
            assertTrue(pushed.await(2,TimeUnit.SECONDS))
            Thread.sleep(130)
            assertEquals(1,hits.get())
        } finally { scheduler.close() }
    }

    private fun request(pid: String, owner: String) = GaugePidScheduler.Request(pid, owner)

    @Test fun duplicateDashboardPidsUseOneJobWithBothConsumers() {
        val shared = CountDownLatch(1)
        val scheduler = GaugePidScheduler<String>(50L) { pid, targets, period ->
            if (pid == "rpm" && targets.toSet() == setOf("foreground", "background") && period == 50L)
                shared.countDown()
        }
        try {
            scheduler.replace("foreground", listOf(request("rpm", "foreground"), request("hp", "foreground")))
            scheduler.replace("background", listOf(request("rpm", "background"), request("oil", "background")))
            assertEquals(setOf("rpm", "hp", "oil"), scheduler.activePids())
            assertTrue(shared.await(5, TimeUnit.SECONDS))
            assertFalse(scheduler.hasTerminated("foreground"))
            scheduler.remove("foreground")
            assertEquals(setOf("rpm", "oil"), scheduler.activePids())
            scheduler.remove("background")
            assertTrue(scheduler.activePids().isEmpty())
        } finally { scheduler.close() }
    }

    @Test fun slowRpmDoesNotSerializeOilPressure() {
        val rpmEntered = CountDownLatch(1)
        val oilEntered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scheduler = GaugePidScheduler<String>(50L) { pid, _, _ ->
            if (pid == "rpm") {
                rpmEntered.countDown()
                release.await(5, TimeUnit.SECONDS)
            } else if (pid == "oil") oilEntered.countDown()
        }
        try {
            scheduler.replace("dashboard", listOf(request("rpm", "dashboard"), request("oil", "dashboard")))
            assertTrue(rpmEntered.await(5, TimeUnit.SECONDS))
            assertTrue(oilEntered.await(2, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            scheduler.close()
        }
    }

    @Test fun changingManualIntervalCannotOverlapAnInFlightPid() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val revised = CountDownLatch(1)
        val concurrent = AtomicInteger()
        val maxConcurrent = AtomicInteger()
        val scheduler = GaugePidScheduler<String>(100L) { pid, _, period ->
            if (pid == "rpm") {
            val count = concurrent.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, count) }
            try {
                if (period == 100L) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                } else if (period == 50L) revised.countDown()
            } finally { concurrent.decrementAndGet() }
            }
        }
        try {
            scheduler.replace("dashboard", listOf(request("rpm", "dashboard"), request("oil", "dashboard")))
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            scheduler.setPeriod(50L)
            assertFalse(revised.await(200, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(revised.await(5, TimeUnit.SECONDS))
            assertEquals(1, maxConcurrent.get())
        } finally {
            release.countDown()
            scheduler.close()
        }
    }

    @Test fun removingAndReaddingPidWaitsForRetiredInFlightJob() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val scheduler = GaugePidScheduler<String>(50L) { pid, targets, _ ->
            if (pid == "rpm" && "old" in targets) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            } else if (pid == "rpm" && "new" in targets) resumed.countDown()
        }
        try {
            scheduler.replace("other", listOf(request("oil", "other")))
            scheduler.replace("old", listOf(request("rpm", "old")))
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            scheduler.remove("old")
            assertEquals(setOf("oil"), scheduler.activePids())
            assertFalse(scheduler.idle())
            scheduler.replace("new", listOf(request("rpm", "new")))
            assertFalse(resumed.await(200, TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(resumed.await(5, TimeUnit.SECONDS))
            assertEquals(setOf("rpm", "oil"), scheduler.activePids())
        } finally {
            release.countDown()
            scheduler.close()
        }
    }

    @Test fun transientAcquisitionExceptionDoesNotTerminateTheSchedule() {
        val calls = AtomicInteger()
        val recovered = CountDownLatch(1)
        val errors = AtomicInteger()
        val scheduler = GaugePidScheduler<String>(50L, onError = { errors.incrementAndGet() }) { _, _, _ ->
            if (calls.incrementAndGet() == 1) throw IllegalStateException("temporary")
            recovered.countDown()
        }
        try {
            scheduler.replace("dashboard", listOf(request("oil", "dashboard")))
            assertTrue(recovered.await(5, TimeUnit.SECONDS))
            assertEquals(1, errors.get())
            assertFalse(scheduler.hasTerminated("dashboard"))
        } finally { scheduler.close() }
    }
}
