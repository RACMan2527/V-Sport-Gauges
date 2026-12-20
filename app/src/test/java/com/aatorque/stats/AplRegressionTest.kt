package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AplRegressionTest {
    private fun high(t: Long) = AplEventDetector.Input(3000.0, 80.0, 90.0, t, t, t)
    private fun low(t: Long) = AplEventDetector.Input(1500.0, 10.0, 20.0, t, t, t)
    private val none = AplEventDetector.Action.NONE
    private val start = AplEventDetector.Action.START
    private val finish = AplEventDetector.Action.FINISH

    @Test fun requiresReadinessAndDistinctTokens() {
        val d = AplEventDetector()
        assertEquals(none, d.update(0, high(1), false))
        assertEquals(none, d.update(200, high(1), true))
        assertEquals(none, d.update(600, high(1), true))
        assertEquals(start, d.update(800, high(2), true))
    }

    @Test fun releaseAndPostWindow() {
        val d = AplEventDetector()
        d.update(0, high(1), true)
        assertEquals(start, d.update(400, high(2), true))
        d.update(600, low(3), true)
        assertEquals(none, d.update(1600, low(4), true))
        assertEquals(none, d.update(6599, low(5), true))
        assertEquals(finish, d.update(6600, low(6), true))
        assertFalse(d.recording)
    }

    @Test fun retriggerExtendsEvent() {
        val d = AplEventDetector()
        d.update(0, high(1), true)
        d.update(400, high(2), true)
        d.update(600, low(3), true)
        d.update(1600, low(4), true)
        d.update(2000, high(5), true)
        d.update(2400, high(6), true)
        assertEquals(none, d.update(6600, high(7), true))
        assertTrue(d.recording)
    }

    @Test fun capRequiresReleaseBeforeRestart() {
        val d = AplEventDetector()
        d.update(0, high(1), true)
        d.update(400, high(2), true)
        assertEquals(finish, d.update(120400, high(3), true))
        assertEquals(none, d.update(121000, high(4), true))
        d.update(121200, low(5), true)
        d.update(121400, high(6), true)
        assertEquals(start, d.update(121800, high(7), true))
    }

    @Test fun missingInputInterruptsTriggerConfirmation() {
        val d = AplEventDetector()
        d.update(0, high(1), true)
        d.update(200, null, true)
        assertEquals(none, d.update(400, high(2), true))
        assertEquals(start, d.update(800, high(3), true))
    }

    @Test fun cacheDoesNotRefreshRepeatedOpaqueTokenOrCrossSessions() {
        val a = PidSampleCache.beginSession()
        val pid = AplPidInventory.RPM
        val q = PidValidator.Quality.VALID
        PidSampleCache.publish(a, pid, 1000.0, 1, q, 100, 1000)
        assertNull(PidSampleCache.snapshot(a)[pid]!!.ageMs(100))
        PidSampleCache.publish(a, pid, 1100.0, 2, q, 200, 1000)
        PidSampleCache.publish(a, pid, 1100.0, 2, q, 500, 1000)
        assertEquals(300L, PidSampleCache.snapshot(a)[pid]!!.ageMs(500))
        PidSampleCache.endSession(a)
        val b = PidSampleCache.beginSession()
        PidSampleCache.publish(a, pid, 1200.0, 3, q, 600, 1000)
        assertTrue(PidSampleCache.snapshot(b).isEmpty())
        PidSampleCache.endSession(b)
    }

    @Test fun learnedCadenceUsesDistinctEpochTokensAndNeverRefreshesRepeatedAge() {
        val session = PidSampleCache.beginSession()
        try {
            val pid = "49,0"
            val q = PidValidator.Quality.VALID
            val epoch = 1_800_000_000_000L
            for (i in 0L..3L) {
                PidSampleCache.publish(session, pid, 70.0, epoch + i * 600L, q, i * 600L, epoch + i * 600L)
            }
            val first = PidSampleCache.snapshot(session).getValue(pid)
            assertEquals(600L, first.sourceIntervalMs)
            assertEquals(1000L, first.freshnessLimitMs)
            PidSampleCache.publish(session, pid, 70.0, epoch + 1800L, q, 2900L, epoch + 2900L)
            val repeat = PidSampleCache.snapshot(session).getValue(pid)
            assertEquals(1100L, repeat.ageMs(2900L))
            assertEquals(1000L, repeat.freshnessLimitMs)
            assertTrue(repeat.ageMs(2900L)!! > repeat.freshnessLimitMs)
        } finally { PidSampleCache.endSession(session) }
    }

    @Test fun guardKeepsTriggerAcquisitionDuringBaselineAndOwnerRebase() {
        AplPollingGuard.start(0L)
        try {
            val initial = AplPollingGuard.decide(0L)
            assertTrue(initial.allowed)
            assertFalse(initial.batch)
            assertEquals("baseline", initial.reason)
            repeat(30) { AplPollingGuard.observeGauge("background", 10L, true, false) }
            AplPollingGuard.decide(10000L)
            repeat(30) { AplPollingGuard.observeGauge("foreground", 10L, true, false) }
            val rebase = AplPollingGuard.decide(20000L)
            assertTrue(rebase.allowed)
            assertFalse(rebase.batch)
            assertEquals("baseline", rebase.reason)
            repeat(30) { AplPollingGuard.observeGauge("foreground", 10L, true, false) }
            assertEquals("normal", AplPollingGuard.decide(30000L).reason)
        } finally { AplPollingGuard.stop() }
    }

    @Test fun regularGaugeLeaseExpiresAfterHandoff() {
        val session = PidSampleCache.beginSession()
        try {
            val pid = AplPidInventory.RPM
            PidSampleCache.request(session, pid, "gauge", 1000L)
            assertTrue(PidSampleCache.regularPolling(session, pid, 1300L, 100L))
            assertFalse(PidSampleCache.regularPolling(session, pid, 1400L, 100L))
            assertFalse(PidSampleCache.regularPolling(session, "49,0", 1300L, 100L))
            assertEquals(2000L, PidSampleCache.triggerAgeLimit(pid, 5000L))
            assertEquals(400L, PidSampleCache.triggerAgeLimit(pid, null))
        } finally { PidSampleCache.endSession(session) }
    }

    @Test fun engineStateDoesNotRenewRepeatedRpm() {
        EngineState.connection(false)
        EngineState.connection(true)
        val epoch = EngineState.connectionStartedAt()
        try {
            assertEquals(EngineState.State.UNKNOWN, EngineState.state(0))
            EngineState.observe(0.0, epoch, 0, epoch)
            assertEquals(EngineState.State.UNKNOWN, EngineState.state(0))
            EngineState.observe(0.0, epoch + 500, 500, epoch + 500)
            assertEquals(EngineState.State.OFF, EngineState.state(500))
            EngineState.observe(600.0, epoch + 1000, 1000, epoch + 1000)
            assertEquals(EngineState.State.UNKNOWN, EngineState.state(1000))
            EngineState.observe(600.0, epoch + 1500, 1500, epoch + 1500)
            assertEquals(EngineState.State.RUNNING, EngineState.state(1500))
            EngineState.observe(600.0, epoch + 1500, 7000, epoch + 7000)
            assertEquals(EngineState.State.UNKNOWN, EngineState.state(7000))
            assertEquals("none", EngineState.stopReason())
            assertEquals(false, EngineState.hasFreshRpm(7000))
            EngineState.observe(650.0, epoch + 7500, 7500, epoch + 7500)
            assertEquals(EngineState.State.UNKNOWN, EngineState.state(7500))
            EngineState.observe(650.0, epoch + 8000, 8000, epoch + 8000)
            assertEquals(EngineState.State.RUNNING, EngineState.state(8000))
        } finally { EngineState.connection(false) }
    }

    @Test fun frozenHighRpmIsNotShutdown() {
        EngineState.connection(false)
        EngineState.connection(true)
        val epoch = EngineState.connectionStartedAt()
        try {
            EngineState.observe(1200.0, epoch, 0, epoch)
            EngineState.observe(1200.0, epoch + 500, 500, epoch + 500)
            EngineState.observe(1200.0, epoch + 500, 6000, epoch + 6000)
            assertEquals(EngineState.State.UNKNOWN, EngineState.state(6000))
        } finally { EngineState.connection(false) }
    }

    @Test fun headerStatusHasSinglePriority() {
        assertEquals(HeaderStatus.Icon.BROKEN_LINK, HeaderStatus.select(true, EngineState.State.OFF, true))
        assertEquals(HeaderStatus.Icon.ENGINE_OFF, HeaderStatus.select(false, EngineState.State.OFF, true))
        assertEquals(HeaderStatus.Icon.ENGINE_OFF, HeaderStatus.select(false, EngineState.State.OFF, false))
        assertEquals(HeaderStatus.Icon.ENGINE_UNKNOWN, HeaderStatus.select(false, EngineState.State.UNKNOWN, true))
        assertEquals(HeaderStatus.Icon.APL, HeaderStatus.select(false, EngineState.State.RUNNING, true))
        assertEquals(HeaderStatus.Icon.NONE, HeaderStatus.select(false, EngineState.State.RUNNING, false))
    }

    @Test fun startupBatteryShowsOnceEvenIfEcuAlreadyConnected() {
        val session = StartupBatterySession()
        assertFalse(session.waiting(true, 0))
        session.start()
        assertTrue(session.waiting(false, 100, dashboardConnected = true))
        session.displayed(100)
        session.start()
        assertTrue(session.waiting(false, 1699, dashboardConnected = true))
        assertFalse(session.waiting(false, 1700, dashboardConnected = true))
        assertFalse(session.waiting(true, 2000))
        session.end()
        session.start()
        assertTrue(session.waiting(true, 3000))
        session.displayed(3000)
        assertTrue(session.waiting(true, 8000))
        assertFalse(session.waiting(false, 8001, dashboardConnected = true))
    }

    @Test fun startupBatteryDoesNotRepeatAfterWaitingEnds() {
        val session = StartupBatterySession()
        session.start()
        session.displayLeft()
        assertTrue(session.waiting(true, 0))
        session.displayed(0)
        assertFalse(session.waiting(false, 200))
        assertFalse(session.waiting(true, 400))
    }

    @Test fun phonePreviewBatterySessionIsIndependentOfProjection() {
        val car = StartupBatterySession()
        val preview = StartupBatterySession().apply { start() }
        assertTrue(preview.waiting(true, 0))
        assertFalse(car.waiting(true, 0))
        car.start()
        preview.displayed(0)
        preview.displayLeft()
        assertFalse(preview.waiting(true, 200))
        assertTrue(car.waiting(true, 200))
        car.displayed(200)
        car.displayLeft()
        val reopenedPreview = StartupBatterySession().apply { start() }
        assertTrue(reopenedPreview.waiting(true, 400))
        assertFalse(car.waiting(true, 400))
    }

    @Test fun suspectSampleDoesNotImplyRequestFailure() {
        assertFalse(PidValidator.Result(PidValidator.Quality.SUSPECT, 0L).requestFailed)
        assertTrue(PidValidator.Result(PidValidator.Quality.SUSPECT, 0L, true).requestFailed)
    }

    @Test fun batteryHeaderPriorityAndDischargeThreshold() {
        assertEquals(HeaderStatus.Icon.BROKEN_LINK,
            HeaderStatus.select(true, EngineState.State.DISCONNECTED, true, true))
        assertEquals(HeaderStatus.Icon.BATTERY,
            HeaderStatus.select(false, EngineState.State.DISCONNECTED, false, true))
        assertEquals(HeaderStatus.Icon.BATTERY,
            HeaderStatus.select(false, EngineState.State.UNKNOWN, true, true))
        assertEquals(HeaderStatus.Icon.APL,
            HeaderStatus.select(false, EngineState.State.RUNNING, true, false))
        assertEquals(HeaderStatus.Discharge.ON_TARGET, HeaderStatus.discharge(0.0))
        assertEquals(HeaderStatus.Discharge.ON_TARGET, HeaderStatus.discharge(0.50))
        assertEquals(HeaderStatus.Discharge.OVER_TARGET, HeaderStatus.discharge(0.50001))
        assertEquals(HeaderStatus.Discharge.UNKNOWN, HeaderStatus.discharge(null))
        assertEquals(HeaderStatus.Discharge.UNKNOWN, HeaderStatus.discharge(Double.NaN))
        assertEquals(HeaderStatus.Discharge.UNKNOWN, HeaderStatus.discharge(Double.POSITIVE_INFINITY))
        assertEquals(HeaderStatus.Discharge.UNKNOWN, HeaderStatus.discharge(-0.1))
    }

    @Test fun aplReadGroupsHonorGuardAndColdPids() {
        val ids = listOf(AplPidInventory.RPM, "49,0", "04,0")
        val all = ids.toSet()
        val singles = ids.map { listOf(it) }
        assertEquals(singles, AplReadPolicy.groups(ids, false, all))
        assertEquals(singles, AplReadPolicy.groups(ids, true, emptySet()))
        assertEquals(singles, AplReadPolicy.groups(ids, true, setOf(ids[0], ids[1])))
        assertEquals(listOf(ids), AplReadPolicy.groups(ids, true, all))
    }

    @Test fun rejectsObservedCrossTalkAndUnstableSourceTokens() {
        val session = PidSampleCache.beginSession()
        val q = PidValidator.Quality.VALID
        val rpm = AplPidInventory.RPM
        val pedal = "49,0"
        val load = "04,0"
        try {
            // Replay the first APL CSV contamination signature.
            PidSampleCache.publish(session, rpm, 769.75, 1L, q, 100L, 1000L)
            PidSampleCache.publish(session, pedal, 769.75, 0L, q, 100L, 1000L)
            PidSampleCache.publish(session, load, 769.75, 0L, q, 100L, 1000L)
            assertEquals(769.75, PidSampleCache.snapshot(session).getValue(rpm).value!!, 0.0)
            for (id in listOf(pedal, load)) {
                val rejected = PidSampleCache.snapshot(session).getValue(id)
                assertEquals(PidValidator.Quality.SUSPECT, rejected.quality)
                assertNull(rejected.value)
            }
            PidSampleCache.publish(session, pedal, 18.823529, 2L, q, 200L, 1000L)
            PidSampleCache.publish(session, load, 18.823529, 0L, q, 200L, 1000L)
            assertNull(PidSampleCache.snapshot(session).getValue(load).value)
            assertFalse(AplReadPolicy.plausible(pedal, 769.75, 2L))
            assertFalse(AplReadPolicy.stable(0L, 0L))
            assertFalse(AplReadPolicy.stable(1L, 2L))
            assertTrue(AplReadPolicy.stable(2L, 2L))
            assertTrue(PidSampleCache.conflictingValue(session, pedal, 31.0, 2L))
            PidSampleCache.publish(session, pedal, 31.0, 2L, q, 300L, 1000L)
            assertNull(PidSampleCache.snapshot(session).getValue(pedal).value)
            PidSampleCache.publish(session, pedal, 20.0, 3L, q, 400L, 1000L)
            assertEquals(20.0, PidSampleCache.snapshot(session).getValue(pedal).value!!, 0.0)
        } finally { PidSampleCache.endSession(session) }
    }

    @Test fun fullWindowRequiresAllTenPidsAndAcceptsFreshCachedValues() {
        val epoch = 1_800_000_000_000L
        fun row(i: Int, missing: String? = null, expired: String? = null,
                suspect: String? = null): AplRecorder.Row {
            val now = i * 200L
            val samples = AplPidInventory.ids.filter { it != missing }.associateWith { id ->
                val value = if (id == AplPidInventory.RPM) 650.0 else 20.0
                val age = if (id == expired) 2100L else 100L
                PidSampleCache.Sample(id, value, epoch + now - age, now, now,
                    if (id == suspect) PidValidator.Quality.SUSPECT else PidValidator.Quality.STALE,
                    1L, age, true, freshnessLimitMs = 2000L)
            }
            return AplRecorder.Row(now, epoch + now, samples)
        }
        val complete = (0 until 50).map { row(it) }
        assertEquals(50, AplWindowQuality.qualifiedRows(complete))
        assertTrue(AplWindowQuality.incompletePids(complete).isEmpty())
        val missingSpeed = (0 until 50).map { row(it, missing = CorePidInventory.OBD_SPEED) }
        assertEquals(0, AplWindowQuality.qualifiedRows(missingSpeed))
        assertEquals(listOf("vehicle_speed"), AplWindowQuality.incompletePids(missingSpeed))
        val missingThrottle = complete.dropLast(1) + row(49, missing = "11,0")
        assertEquals(49, AplWindowQuality.qualifiedRows(missingThrottle))
        assertEquals(listOf("throttle"), AplWindowQuality.incompletePids(missingThrottle))
        assertEquals(49, AplWindowQuality.qualifiedRows(complete.dropLast(1) + row(49, expired = CorePidInventory.OBD_SPEED)))
        assertEquals(49, AplWindowQuality.qualifiedRows(complete.dropLast(1) + row(49, suspect = "49,0")))
    }

    @Test fun inventoryRequiresMatchingPedalMetadata() {
        val statuses = AplPidInventory.verify(listOf("49,0"), listOf("Accelerator Pedal D,Pedal,%,100,0"))
        assertEquals("metadata_present", statuses["pedal"])
        assertEquals("missing", statuses["throttle"])
        assertEquals(10, AplPidInventory.ids.size)
    }

    @Test fun shutdownNeedsIdleRpmStationaryObdSpeedAndAllThreeUnavailable() {
        EngineState.connection(false)
        EngineState.connection(true)
        val epoch = EngineState.connectionStartedAt()
        val token = epoch + 3000L
        val q = PidValidator.Quality.VALID
        EngineState.observe(650.0, token - 500L, 2500L, token - 500L)
        EngineState.observe(650.0, token, 3000L, token)
        try {
            assertEquals(EngineState.State.RUNNING, EngineState.state(3000L))
            fun evidence(speed: Double?, speedToken: Long = token, rpm: Double = 650.0,
                         freshPedal: Boolean = false, rejection: String? = null): Boolean {
                val generation = PidSampleCache.beginSession()
                try {
                    PidSampleCache.publish(generation, CorePidInventory.RPM, rpm, token, q, 3000L, token)
                    PidSampleCache.publish(generation, CorePidInventory.PEDAL, 10.0, token, q, 3000L, token)
                    PidSampleCache.publish(generation, CorePidInventory.ENGINE_LOAD, 15.0, token, q, 3000L, token)
                    if (speed != null)
                        PidSampleCache.publish(generation, CorePidInventory.OBD_SPEED, speed, speedToken, q, 3000L, token)
                    val elapsed = if (rejection != null) 100L else 2100L
                    val wall = token + elapsed
                    val now = 3000L + elapsed
                    if (freshPedal)
                        PidSampleCache.publish(generation, CorePidInventory.PEDAL, 10.0, wall, q, now, wall)
                    if (rejection != null) {
                        for (id in CorePidInventory.ids - CorePidInventory.OBD_SPEED)
                            PidSampleCache.publish(generation, id, null, 0L, PidValidator.Quality.SUSPECT,
                                now, wall, suspectReason = rejection)
                    }
                    return EngineState.shutdownEvidence(PidSampleCache.coreSnapshot(generation), now, wall)
                } finally { PidSampleCache.endSession(generation) }
            }
            assertTrue(evidence(0.0))
            assertFalse(evidence(65.0))
            assertFalse(evidence(25.0))
            assertFalse(evidence(0.0, rpm = 1500.0))
            assertFalse(evidence(null))
            assertFalse(evidence(0.0, speedToken = epoch))
            assertFalse(evidence(0.0, freshPedal = true))
            assertTrue(evidence(0.0, rejection = "invalid_value"))
            assertFalse(evidence(0.0, rejection = "exception_RemoteException"))
            assertFalse(evidence(0.0, rejection = "missing_timestamp"))
            EngineState.markInferredStopped()
            assertEquals(EngineState.State.OFF, EngineState.state(5100L))
            assertEquals("OFF_INFERRED", EngineState.stopReason())
            EngineState.observe(0.0, token + 2200L, 5200L, token + 2200L)
            assertEquals("none", EngineState.stopReason())
            assertTrue(EngineState.hasFreshRpm(5200L))
        } finally { EngineState.connection(false) }
    }

    @Test fun restorationAcceptsFreshZeroButRejectsOldOrUntrustedRpm() {
        val epoch = 1_800_000_000_000L
        val now = 3000L
        val wall = epoch + now
        fun sample(value: Double, token: Long = wall,
                   quality: PidValidator.Quality = PidValidator.Quality.VALID) =
            PidSampleCache.Sample(CorePidInventory.RPM, value, token, now, now, quality,
                1L, wall - token, true)
        assertTrue(freshParkingRpm(sample(0.0), epoch, 0L, now, wall))
        assertTrue(freshParkingRpm(sample(650.0), epoch, 0L, now, wall))
        assertTrue(freshParkingRpm(sample(0.0, quality = PidValidator.Quality.STALE), epoch, 0L, now, wall))
        assertFalse(freshParkingRpm(sample(0.0, wall - 2100L), epoch, 0L, now, wall))
        assertFalse(freshParkingRpm(sample(0.0), wall + 1L, 0L, now, wall))
        assertFalse(freshParkingRpm(sample(0.0), epoch, wall, now, wall))
        assertFalse(freshParkingRpm(sample(0.0, wall + 1L), epoch, 0L, now, wall))
        assertFalse(freshParkingRpm(sample(0.0, quality = PidValidator.Quality.SUSPECT), epoch, 0L, now, wall))
        assertFalse(freshParkingRpm(sample(8000.0), epoch, 0L, now, wall))
    }

    @Test fun coreCacheRetainsLastUsableSpeedWithoutInventingZero() {
        val generation = PidSampleCache.beginSession()
        val speed = CorePidInventory.OBD_SPEED
        val epoch = 1_800_000_000_000L
        try {
            PidSampleCache.publish(generation, speed, 42.0, epoch, PidValidator.Quality.VALID, 0L, epoch)
            PidSampleCache.publish(generation, speed, null, 0L, PidValidator.Quality.SUSPECT,
                100L, epoch + 100L, suspectReason = "null_value")
            val samples = PidSampleCache.coreSnapshot(generation)
            assertNull(samples.latest.getValue(speed).value)
            assertEquals("null_value", samples.latest.getValue(speed).suspectReason)
            assertEquals(42.0, samples.lastUsable.getValue(speed).value!!, 0.0)
            assertEquals(epoch, samples.lastUsable.getValue(speed).sourceToken)
        } finally { PidSampleCache.endSession(generation) }
        assertTrue(PidSampleCache.coreSnapshot(generation).lastUsable.isEmpty())
    }


    @Test fun guardContinuesSingletonAcquisitionWhenGaugeWorkloadDisappears() {
        AplPollingGuard.start(0L)
        try {
            repeat(30) { AplPollingGuard.observeGauge("foreground", 10L, true, false) }
            AplPollingGuard.decide(10000L)
            val noGauge = AplPollingGuard.decide(20000L)
            assertTrue(noGauge.allowed)
            assertFalse(noGauge.batch)
            assertTrue(AplPollingGuard.decide(30000L).allowed)
        } finally { AplPollingGuard.stop() }
    }
    @Test fun guardDoesNotThrottleWhenOnlyCachedSourceAgeIncreases() {
        AplPollingGuard.start(0L)
        try {
            repeat(40) { AplPollingGuard.observeGauge("foreground", 10L, true, false) }
            assertEquals("normal", AplPollingGuard.decide(10_000L).reason)
            for (now in 20_000L..60_000L step 10_000L) {
                repeat(40) { AplPollingGuard.observeGauge("foreground", 10L, true, true) }
                val decision = AplPollingGuard.decide(now)
                assertTrue(decision.allowed)
                assertTrue(decision.batch)
                assertEquals("normal", decision.reason)
            }
        } finally { AplPollingGuard.stop() }
    }

    @Test fun guardStillThrottlesGenuineResponseFailures() {
        AplPollingGuard.start(0L)
        try {
            repeat(40) { AplPollingGuard.observeGauge("foreground", 10L, true, false) }
            assertEquals("normal", AplPollingGuard.decide(10_000L).reason)
            repeat(40) { AplPollingGuard.observeGauge("foreground", 10L, it < 36, false) }
            assertEquals("backoff", AplPollingGuard.decide(20_000L).reason)
            repeat(40) { AplPollingGuard.observeGauge("foreground", 10L, it < 36, false) }
            val suspended = AplPollingGuard.decide(30_000L)
            assertFalse(suspended.allowed)
            assertEquals("suspended", suspended.reason)
        } finally { AplPollingGuard.stop() }
    }

    @Test fun guardStillRespondsToActualGaugeLatencyIncrease() {
        AplPollingGuard.start(0L)
        try {
            repeat(40) { AplPollingGuard.observeGauge("foreground", 10L, true, false) }
            assertEquals("normal", AplPollingGuard.decide(10_000L).reason)
            repeat(40) { AplPollingGuard.observeGauge("foreground", 15L, true, false) }
            assertEquals("backoff", AplPollingGuard.decide(20_000L).reason)
        } finally { AplPollingGuard.stop() }
    }

}
