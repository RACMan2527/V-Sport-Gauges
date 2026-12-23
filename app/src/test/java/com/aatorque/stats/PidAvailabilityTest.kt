package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PidAvailabilityTest {
    private val distance = "ff1204,0"
    private val rpm = CorePidInventory.RPM
    private val speed = CorePidInventory.OBD_SPEED
    private val wall = 1_800_000_000_000L
    private val data = PidDataStore()
    private var session = data.beginSession(0, wall)
    private fun publish(pid: String, now: Long, token: Long = wall + now, value: Double = 0.0,
                        outcome: PidDataStore.Outcome = PidDataStore.Outcome.VALID) {
        assertTrue(data.publish(session,pid,now,now,wall+now,outcome,value,token))
    }
    private fun evidence(now: Long, ids: Set<String> = CorePidInventory.ids + distance) =
        PidHealthEvidence(data.snapshot(session,ids),data.learnedCustom(),now,wall+now,session.startedWallMs)
    private fun core(now: Long, token: Long = wall + now, speedValue: Double = 0.0) {
        for(pid in CorePidInventory.ids) publish(pid,now,token,if(pid==rpm) 700.0 else if(pid==speed) speedValue else 0.0)
    }
    @Test fun stationaryRepeatedDistanceDoesNotBecomeUnavailable() {
        for(now in 0L..300_000L step 2000L) {
            publish(distance,now,wall,17.0)
            assertTrue(evidence(now).missing(setOf(distance)).isEmpty())
        }
    }
    @Test fun noRecentResponseOrInvalidValueRemainsMissing() {
        publish(distance,0,wall,17.0)
        assertEquals(PidHealthEvidence.Status.UNRESPONSIVE,evidence(15_001).status(distance))
        publish(distance,16_000,wall,17.0,PidDataStore.Outcome.INVALID)
        assertEquals(PidHealthEvidence.Status.INVALID,evidence(16_000).status(distance))
        publish(distance,17_000,wall+18_000,17.0)
        assertEquals(PidHealthEvidence.Status.INVALID,evidence(17_000).status(distance))
    }
    @Test fun stationaryHeldPedalSpeedAndLoadAreNotFaultsWhileRpmResponds() {
        core(0)
        for(pid in CorePidInventory.ids) publish(pid,6000,if(pid==rpm) wall+6000 else wall,if(pid==rpm) 700.0 else 0.0)
        assertTrue(evidence(6000).coreFaults().isEmpty())
        assertTrue(evidence(6000).readinessMissing().isNotEmpty())
    }
    @Test fun correlatedCoreFreezeAndRestorationUseIdenticalStore() {
        core(0)
        val baseline=evidence(0).baseline(CorePidInventory.ids)
        core(6000,wall)
        assertEquals(CorePidInventory.ids,evidence(6000).coreFaults())
        assertEquals(CorePidInventory.ids,evidence(6000).pending(baseline,5000))
        core(6100)
        assertTrue(evidence(6100).coreFaults().isEmpty())
        assertTrue(evidence(6100).pending(baseline,5000).isEmpty())
        assertEquals(PidHealthEvidence.Status.WAITING,evidence(6100).status(distance))
    }
    @Test fun parkedCacheDoesNotTriggerWatchdogButMissingResponsesDo() {
        val watchdog=PidAvailabilityWatchdog()
        val recoveries=mutableListOf<Set<String>>()
        val required=setOf(distance)
        fun update(now:Long)=watchdog.update(now,true,false,required,{ _,missing -> recoveries.add(missing) },
            observedMissing=evidence(now).missing(required))
        for(now in 0L..300_000L step 2000L) { publish(distance,now,wall,17.0);update(now) }
        assertTrue(recoveries.isEmpty())
        for(now in 302_000L..350_000L step 2000L) update(now)
        assertEquals(listOf(required),recoveries)
    }
    @Test fun learnedCustomHeldSourceOnlyFaultsWithMotionEvidence() {
        val gm="221154,0"
        publish(gm,0,wall,30.0);publish(gm,1000,wall+1000,30.0)
        publish(gm,32_000,wall+1000,30.0);publish(speed,32_000,value=0.0)
        assertTrue(evidence(32_000,setOf(gm,speed)).stalledCustom(setOf(gm)).isEmpty())
        publish(speed,32_100,value=60.0)
        val e=evidence(32_100,setOf(gm,speed))
        assertEquals(setOf(gm),e.stalledCustom(setOf(gm)))
        assertEquals(PidHealthEvidence.Status.RESPONDING,e.status(gm))
        publish(gm,32_200,value=30.0)
        assertTrue(evidence(32_200,setOf(gm,speed)).stalledCustom(setOf(gm)).isEmpty())
    }
    @Test fun learnedCustomSurvivesReconnectWithoutRetainingReadings() {
        val ids=setOf("221c1b,-318725782","e15b07,-2138499810")
        for(pid in ids) { publish(pid,0);publish(pid,1000) }
        assertEquals(ids,data.learnedCustom())
        data.endSession(session);session=data.beginSession(2000,wall+2000)
        assertEquals(ids,evidence(40_000,ids).stalledCustom(ids))
        assertTrue(data.snapshot(session,ids).isEmpty())
    }
    @Test fun recoveryRequiresPostAttemptActualResponsesAndCoreTokenAdvance() {
        core(0);publish(distance,0,wall,17.0)
        val targets=setOf(rpm,distance)
        val baseline=evidence(0).baseline(targets)
        assertEquals(targets,evidence(1000).pending(baseline,1000))
        publish(rpm,1000,wall,700.0);publish(distance,1000,wall,17.0)
        assertEquals(setOf(rpm),evidence(1000).pending(baseline,1000))
        publish(rpm,2000,value=700.0)
        assertTrue(evidence(2000).pending(baseline,1000).isEmpty())
        data.endSession(session);session=data.beginSession(3000,wall+3000)
        assertEquals(targets,evidence(3000).pending(baseline,1000))
    }
    @Test fun monitorOnlyAlertsSustainedActualFaultsAndIgnoresUnrelatedAuxiliary() {
        val monitor=PidHealthMonitor()
        val owners=(CorePidInventory.ids+distance).associateWith { listOf("core") }
        core(0)
        assertEquals(PidHealthMode.HIDDEN,monitor.update(session.generation,evidence(0),owners,emptySet(),true).mode)
        core(6000,wall)
        assertEquals(PidHealthMode.HIDDEN,monitor.update(session.generation,evidence(6000),owners,emptySet(),true).mode)
        core(8000,wall)
        assertEquals(PidHealthMode.YELLOW,monitor.update(session.generation,evidence(8000),owners,emptySet(),true).mode)
        core(11_000,wall)
        assertEquals(PidHealthMode.RED,monitor.update(session.generation,evidence(11_000),owners,emptySet(),true).mode)
        core(11_100)
        val restored=monitor.update(session.generation,evidence(11_100),owners,emptySet(),true)
        assertEquals(PidHealthMode.HIDDEN,restored.mode)
        assertTrue(restored.recovered)
    }
    @Test fun unchangedTimestampCannotAuthenticateChangedDistance() {
        assertFalse(TripSnapshot.validResponse(17.1,wall,TripSnapshot.maximum(distance),wall+60_000,17.0,wall))
        assertFalse(TripSnapshot.validResponse(Double.NaN,wall,TripSnapshot.maximum(distance),wall+60_000,17.0,wall))
    }
    @Test fun aplOnlyCustomFreezeIsVisibleWithoutPromotingItToCoreRecoveryFault() {
        val hp = AplPidInventory.requirements.first { it.key == "horsepower" }.id
        val ids = CorePidInventory.ids + hp
        val owners = ids.associateWith { if (it == hp) listOf("apl") else listOf("core") }
        val monitor = PidHealthMonitor()
        core(0); publish(hp, 0, wall, 30.0)
        core(1000, speedValue = 60.0); publish(hp, 1000, wall + 1000, 30.0)
        monitor.update(session.generation, evidence(1000, ids), owners, emptySet(), true)
        core(32_000, speedValue = 60.0); publish(hp, 32_000, wall + 1000, 30.0)
        val stopped = monitor.update(session.generation, evidence(32_000, ids), owners, emptySet(), true)
        assertEquals(PidHealthEvidence.Status.SOURCE_STOPPED, stopped.rows.single { it.id == hp }.status)
        assertFalse(stopped.rows.single { it.id == hp }.alertTracked)
        assertEquals(PidHealthMode.HIDDEN, stopped.mode)
        core(33_000, speedValue = 0.0); publish(hp, 33_000, wall + 1000, 30.0)
        val stationary = monitor.update(session.generation, evidence(33_000, ids), owners, emptySet(), true)
        assertEquals(PidHealthEvidence.Status.RESPONDING, stationary.rows.single { it.id == hp }.status)
    }
}
